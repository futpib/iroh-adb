use anyhow::{Context, Result, bail};
use iroh::{
    Endpoint, EndpointId, SecretKey,
    endpoint::Connection,
    protocol::{AcceptError, ProtocolHandler, Router},
};
use n0_watcher::Watcher;
use serde_json::{Value, json};
use std::{
    collections::HashSet,
    fs::{self, OpenOptions},
    io::{Read, Write},
    net::{Ipv4Addr, SocketAddr},
    path::Path,
    sync::{
        Arc, LazyLock, Mutex,
        atomic::{AtomicU64, Ordering},
    },
    time::Duration,
};
use tokio::{io::AsyncWriteExt, net::TcpStream};

pub const ALPN: &[u8] = b"iroh-adb/1";
const HEADER: &[u8; 4] = b"ADB1";

pub fn identity(directory: &Path) -> Result<SecretKey> {
    fs::create_dir_all(directory)?;
    let path = directory.join("identity.key");
    let mut options = OpenOptions::new();
    options.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    match options.open(&path) {
        Ok(mut file) => {
            let key = SecretKey::generate();
            file.write_all(&key.to_bytes())?;
            file.sync_all()?;
            Ok(key)
        }
        Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => {
            let mut bytes = Vec::new();
            fs::File::open(path)?.read_to_end(&mut bytes)?;
            let key: [u8; 32] = bytes
                .try_into()
                .map_err(|_| anyhow::anyhow!("Invalid identity file; refusing to replace it"))?;
            Ok(SecretKey::from_bytes(&key))
        }
        Err(error) => Err(error.into()),
    }
}

pub fn parse_peers(peers: &[String]) -> Result<HashSet<EndpointId>> {
    let peers = peers
        .iter()
        .map(|peer| peer.parse().context("Invalid trusted device ID"))
        .collect::<Result<HashSet<_>>>()?;
    if peers.is_empty() {
        bail!("Add at least one trusted computer before starting");
    }
    Ok(peers)
}

pub async fn endpoint(key: SecretKey) -> Result<Endpoint> {
    let builder = Endpoint::builder(iroh::endpoint::presets::N0)
        .secret_key(key)
        .alpns(vec![ALPN.to_vec()]);
    #[cfg(target_os = "android")]
    let builder = builder.transport_config(
        iroh::endpoint::QuicTransportConfig::builder()
            .enable_segmentation_offload(false)
            .build(),
    );
    Ok(builder.bind().await?)
}

#[derive(Debug, Default)]
pub struct Counters {
    pub active: AtomicU64,
    pub accepted: AtomicU64,
    pub denied: AtomicU64,
    pub last_error: Mutex<String>,
}

#[derive(Debug, Clone)]
pub struct AdbProtocol {
    peers: HashSet<EndpointId>,
    port: u16,
    pub counters: Arc<Counters>,
}

impl AdbProtocol {
    pub fn new(peers: HashSet<EndpointId>, port: u16) -> Result<Self> {
        if peers.is_empty() || port == 0 {
            bail!("Trusted peers and a nonzero ADB port are required");
        }
        Ok(Self {
            peers,
            port,
            counters: Arc::default(),
        })
    }

    async fn forward(&self, connection: &Connection) -> Result<()> {
        let (mut send, mut recv) =
            tokio::time::timeout(Duration::from_secs(10), connection.accept_bi()).await??;
        let mut header = [0; 4];
        tokio::time::timeout(Duration::from_secs(5), recv.read_exact(&mut header)).await??;
        if &header == b"PING" {
            send.write_all(b"PONG").await?;
            send.finish()?;
            send.stopped().await?;
            return Ok(());
        }
        if &header != HEADER {
            bail!("Unsupported tunnel protocol");
        }
        let tcp = tokio::time::timeout(
            Duration::from_secs(5),
            TcpStream::connect((Ipv4Addr::LOCALHOST, self.port)),
        )
        .await??;
        send.write_all(&[1]).await?;
        self.counters.accepted.fetch_add(1, Ordering::Relaxed);
        self.counters.active.fetch_add(1, Ordering::Relaxed);
        let _guard = ActiveGuard(self.counters.clone());
        pump(tcp, send, recv).await
    }
}

struct ActiveGuard(Arc<Counters>);
impl Drop for ActiveGuard {
    fn drop(&mut self) {
        self.0.active.fetch_sub(1, Ordering::Relaxed);
    }
}

impl ProtocolHandler for AdbProtocol {
    async fn accept(&self, connection: Connection) -> std::result::Result<(), AcceptError> {
        if !self.peers.contains(&connection.remote_id()) {
            self.counters.denied.fetch_add(1, Ordering::Relaxed);
            connection.close(1u32.into(), b"Computer is not trusted");
            return Ok(());
        }
        if let Err(error) = self.forward(&connection).await {
            *self.counters.last_error.lock().unwrap() = error.to_string();
            connection.close(2u32.into(), b"ADB connection ended");
        }
        Ok(())
    }
}

pub async fn pump(
    tcp: TcpStream,
    mut send: iroh::endpoint::SendStream,
    mut recv: iroh::endpoint::RecvStream,
) -> Result<()> {
    tcp.set_nodelay(true)?;
    let (mut read, mut write) = tcp.into_split();
    let upload = async {
        tokio::io::copy(&mut read, &mut send).await?;
        send.finish()?;
        send.stopped().await?;
        Ok::<_, anyhow::Error>(())
    };
    let download = async {
        tokio::io::copy(&mut recv, &mut write).await?;
        write.shutdown().await?;
        Ok::<_, anyhow::Error>(())
    };
    tokio::try_join!(upload, download)?;
    Ok(())
}

pub async fn connect_tcp(endpoint: &Endpoint, device: EndpointId, tcp: TcpStream) -> Result<()> {
    let connection =
        tokio::time::timeout(Duration::from_secs(20), endpoint.connect(device, ALPN)).await??;
    let (mut send, mut recv) = connection.open_bi().await?;
    send.write_all(HEADER).await?;
    let mut ack = [0];
    tokio::time::timeout(Duration::from_secs(10), recv.read_exact(&mut ack)).await??;
    if ack != [1] {
        bail!("Phone rejected the ADB connection");
    }
    let result = pump(tcp, send, recv).await;
    connection.close(0u32.into(), b"TCP connection closed");
    result
}

pub async fn probe(endpoint: &Endpoint, device: EndpointId) -> Result<()> {
    tokio::time::timeout(Duration::from_secs(30), async {
        let connection = endpoint.connect(device, ALPN).await?;
        let (mut send, mut recv) = connection.open_bi().await?;
        send.write_all(b"PING").await?;
        send.finish()?;
        let reply = recv.read_to_end(4).await?;
        if reply != b"PONG" {
            bail!("Invalid reachability response");
        }
        Ok::<_, anyhow::Error>(())
    })
    .await?
}

pub fn loopback_address(value: &str) -> Result<SocketAddr> {
    let address: SocketAddr = value.parse()?;
    if !address.ip().is_loopback() || address.port() == 0 {
        bail!("The local listener must use a loopback address and nonzero port");
    }
    Ok(address)
}

static RUNTIME: LazyLock<tokio::runtime::Runtime> = LazyLock::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .expect("Tokio runtime")
});
static SERVER: LazyLock<tokio::sync::Mutex<Option<Server>>> =
    LazyLock::new(|| tokio::sync::Mutex::new(None));
struct Server {
    router: Router,
    counters: Arc<Counters>,
    port: u16,
}

pub async fn request(value: Value) -> Result<Value> {
    match value["method"].as_str().unwrap_or("") {
        "identity" => {
            let path = value["directory"]
                .as_str()
                .context("Missing state directory")?;
            Ok(json!({"deviceId":identity(Path::new(path))?.public().to_string()}))
        }
        "start" => {
            let path = value["directory"]
                .as_str()
                .context("Missing state directory")?;
            let peers: Vec<String> = serde_json::from_value(value["peers"].clone())?;
            let peers = parse_peers(&peers)?;
            let port = value["port"]
                .as_u64()
                .filter(|port| *port > 0 && *port <= u16::MAX as u64)
                .context("Invalid ADB port")? as u16;
            let mut state = SERVER.lock().await;
            if let Some(server) = state.take() {
                server.router.shutdown().await?;
            }
            let endpoint = endpoint(identity(Path::new(path))?).await?;
            let protocol = AdbProtocol::new(peers, port)?;
            let counters = protocol.counters.clone();
            let router = Router::builder(endpoint).accept(ALPN, protocol).spawn();
            *state = Some(Server {
                router,
                counters,
                port,
            });
            Ok(json!({}))
        }
        "stop" => {
            if let Some(server) = SERVER.lock().await.take() {
                server.router.shutdown().await?;
            }
            Ok(json!({}))
        }
        "networkChange" => {
            let endpoint = SERVER
                .lock()
                .await
                .as_ref()
                .map(|server| server.router.endpoint().clone());
            if let Some(endpoint) = endpoint {
                endpoint.network_change().await;
            }
            Ok(json!({}))
        }
        "status" => {
            let state = SERVER.lock().await;
            if let Some(server) = state.as_ref() {
                let ready = matches!(
                    tokio::time::timeout(
                        Duration::from_millis(500),
                        TcpStream::connect((Ipv4Addr::LOCALHOST, server.port))
                    )
                    .await,
                    Ok(Ok(_))
                );
                let relays = server.router.endpoint().home_relay_status().get();
                Ok(
                    json!({"running":true,"adbReady":ready,"relayReady":relays.iter().any(|relay| relay.is_connected()),"deviceId":server.router.endpoint().id().to_string(),"active":server.counters.active.load(Ordering::Relaxed),"accepted":server.counters.accepted.load(Ordering::Relaxed),"denied":server.counters.denied.load(Ordering::Relaxed),"transportError":server.counters.last_error.lock().unwrap().clone()}),
                )
            } else {
                Ok(json!({"running":false,"adbReady":false,"active":0}))
            }
        }
        _ => bail!("Unknown method"),
    }
}

#[cfg_attr(not(target_os = "android"), allow(dead_code))]
fn native_request(text: &str) -> String {
    let result = std::panic::catch_unwind(|| {
        RUNTIME.block_on(async {
            tokio::time::timeout(
                Duration::from_secs(25),
                request(serde_json::from_str(text)?),
            )
            .await?
        })
    });
    match result {
        Ok(Ok(value)) => json!({"ok":true,"result":value}).to_string(),
        Ok(Err(error)) => json!({"ok":false,"error":format!("{error:#}")}).to_string(),
        Err(_) => json!({"ok":false,"error":"Native transport failed"}).to_string(),
    }
}

#[cfg(target_os = "android")]
mod android;

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn identity_survives_restart_and_corruption_is_not_replaced() {
        let dir = tempfile::tempdir().unwrap();
        let first = identity(dir.path()).unwrap();
        assert_eq!(first.public(), identity(dir.path()).unwrap().public());
        fs::write(dir.path().join("identity.key"), b"broken").unwrap();
        assert!(identity(dir.path()).is_err());
        assert_eq!(
            fs::read(dir.path().join("identity.key")).unwrap(),
            b"broken"
        );
    }
    #[test]
    fn configuration_fails_closed() {
        assert!(parse_peers(&[]).is_err());
        assert!(parse_peers(&["not a key".into()]).is_err());
        assert!(loopback_address("0.0.0.0:5556").is_err());
        assert!(loopback_address("192.168.1.1:5556").is_err());
        assert!(loopback_address("127.0.0.1:5556").is_ok());
        assert!(loopback_address("[::1]:5556").is_ok());
        let response: Value = serde_json::from_str(&native_request("invalid json")).unwrap();
        assert_eq!(response["ok"], false);
    }
}
