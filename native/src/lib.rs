use anyhow::{Context, Result, bail};
use iroh::{
    Endpoint, EndpointId, SecretKey,
    endpoint::{Connection, ConnectionError, QuicTransportConfig},
};
use n0_watcher::Watcher;
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    fs::{self, OpenOptions},
    io::{Read, Write},
    net::{Ipv4Addr, SocketAddr},
    path::Path,
    sync::{
        Arc, LazyLock, Mutex,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, Instant},
};
use tokio::{
    io::AsyncWriteExt,
    net::TcpStream,
    sync::Semaphore,
    task::{JoinHandle, JoinSet},
};

mod limits;
use limits::{RetryBackoff, TokenBucket};

pub const ALPN: &[u8] = b"iroh-adb/1";
const HEADER: &[u8; 4] = b"ADB1";
pub const MAX_PEER_CONNECTIONS: usize = 4;
pub const MAX_CONNECTIONS: usize = 16;
pub const MAX_HANDSHAKES: usize = 8;
pub const SETUP_TIMEOUT: Duration = Duration::from_secs(15);

pub fn transport_config() -> QuicTransportConfig {
    let config = QuicTransportConfig::builder()
        .max_concurrent_bidi_streams(1u32.into())
        .max_concurrent_uni_streams(0u32.into())
        .stream_receive_window((4u32 * 1024 * 1024).into())
        .receive_window((4u32 * 1024 * 1024).into())
        .send_window(4 * 1024 * 1024)
        .datagram_receive_buffer_size(None);
    #[cfg(target_os = "android")]
    let config = config.enable_segmentation_offload(false);
    config.build()
}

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
        .transport_config(transport_config());
    Ok(builder.bind().await?)
}

#[derive(Debug, Default)]
pub struct Counters {
    active: Mutex<HashMap<EndpointId, usize>>,
    pub accepted: AtomicU64,
    pub denied: AtomicU64,
    pub limited: AtomicU64,
    pub last_error: Mutex<String>,
}

#[derive(Debug, Clone)]
pub struct AdbProtocol {
    peers: Arc<HashMap<EndpointId, PeerAdmission>>,
    sessions: Arc<Semaphore>,
    port: u16,
    pub counters: Arc<Counters>,
}

#[derive(Debug)]
struct PeerAdmission {
    sessions: Semaphore,
    rate: Mutex<TokenBucket>,
}

impl AdbProtocol {
    pub fn new(peers: HashSet<EndpointId>, port: u16) -> Result<Self> {
        if peers.is_empty() || port == 0 {
            bail!("Trusted peers and a nonzero ADB port are required");
        }
        Ok(Self {
            peers: Arc::new(
                peers
                    .into_iter()
                    .map(|id| {
                        (
                            id,
                            PeerAdmission {
                                sessions: Semaphore::new(MAX_PEER_CONNECTIONS),
                                rate: Mutex::new(TokenBucket::new(8, 1)),
                            },
                        )
                    })
                    .collect(),
            ),
            sessions: Arc::new(Semaphore::new(MAX_CONNECTIONS)),
            port,
            counters: Arc::default(),
        })
    }

    async fn forward(&self, connection: &Connection) -> Result<()> {
        let tunnel = tokio::time::timeout(SETUP_TIMEOUT, async {
            let (mut send, mut recv) = connection.accept_bi().await?;
            let mut header = [0; 4];
            recv.read_exact(&mut header).await?;
            if &header == b"PING" {
                send.write_all(b"PONG").await?;
                send.finish()?;
                send.stopped().await?;
                return Ok(None);
            }
            if &header != HEADER {
                bail!("Unsupported tunnel protocol");
            }
            let tcp = TcpStream::connect((Ipv4Addr::LOCALHOST, self.port)).await?;
            send.write_all(&[1]).await?;
            Ok::<_, anyhow::Error>(Some((tcp, send, recv)))
        })
        .await??;
        let Some((tcp, send, recv)) = tunnel else {
            return Ok(());
        };
        self.counters.accepted.fetch_add(1, Ordering::Relaxed);
        let _guard = self.counters.track(connection.remote_id());
        pump(tcp, send, recv).await
    }
}

impl Counters {
    fn track(&self, id: EndpointId) -> ActiveGuard<'_> {
        *self.active.lock().unwrap().entry(id).or_default() += 1;
        ActiveGuard(self, id)
    }

    pub fn active_peers(&self) -> HashMap<EndpointId, usize> {
        self.active.lock().unwrap().clone()
    }
}

struct ActiveGuard<'a>(&'a Counters, EndpointId);
impl Drop for ActiveGuard<'_> {
    fn drop(&mut self) {
        let mut active = self.0.active.lock().unwrap();
        let count = active.get_mut(&self.1).unwrap();
        *count -= 1;
        if *count == 0 {
            active.remove(&self.1);
        }
    }
}

impl AdbProtocol {
    async fn accept(&self, connection: Connection) {
        let Some(peer) = self.peers.get(&connection.remote_id()) else {
            self.counters.denied.fetch_add(1, Ordering::Relaxed);
            connection.close(1u32.into(), b"Computer is not trusted");
            return;
        };
        let permits = peer.sessions.try_acquire().and_then(|peer_permit| {
            self.sessions
                .try_acquire()
                .map(|total| (peer_permit, total))
        });
        let Ok(_permits) = permits else {
            self.counters.limited.fetch_add(1, Ordering::Relaxed);
            connection.close(3u32.into(), b"Too many connections; retry later");
            return;
        };
        if !peer.rate.lock().unwrap().take(Instant::now()) {
            self.counters.limited.fetch_add(1, Ordering::Relaxed);
            connection.close(3u32.into(), b"Too many connections; retry later");
            return;
        }
        let result = tokio::select! {
            result = self.forward(&connection) => result,
            _ = connection.closed() => Ok(()),
        };
        if let Err(error) = result {
            *self.counters.last_error.lock().unwrap() = error.to_string();
            connection.close(2u32.into(), b"ADB connection ended");
        }
    }

    pub fn spawn(self, endpoint: Endpoint) -> AdbServer {
        endpoint.set_alpns(vec![ALPN.to_vec()]);
        let accept_endpoint = endpoint.clone();
        let task = tokio::spawn(async move {
            let pending = Arc::new(Semaphore::new(MAX_HANDSHAKES));
            let mut rate = TokenBucket::new(40, 20);
            let mut tasks = JoinSet::new();
            loop {
                tokio::select! {
                    incoming = accept_endpoint.accept() => {
                        let Some(incoming) = incoming else { break; };
                        if !rate.take(Instant::now()) {
                            self.counters.limited.fetch_add(1, Ordering::Relaxed);
                            incoming.ignore();
                            continue;
                        }
                        if !incoming.remote_addr_validated() {
                            if let Err(error) = incoming.retry() {
                                error.into_incoming().ignore();
                            }
                            continue;
                        }
                        if tasks.len() >= MAX_HANDSHAKES + MAX_CONNECTIONS {
                            self.counters.limited.fetch_add(1, Ordering::Relaxed);
                            incoming.refuse();
                            continue;
                        }
                        let Ok(permit) = pending.clone().try_acquire_owned() else {
                            self.counters.limited.fetch_add(1, Ordering::Relaxed);
                            incoming.refuse();
                            continue;
                        };
                        let protocol = self.clone();
                        tasks.spawn(async move {
                            let result = tokio::time::timeout(Duration::from_secs(10), async { incoming.await }).await;
                            drop(permit);
                            if let Ok(Ok(connection)) = result {
                                protocol.accept(connection).await;
                            }
                        });
                    }
                    _ = tasks.join_next(), if !tasks.is_empty() => {}
                }
            }
        });
        AdbServer { endpoint, task }
    }
}

pub struct AdbServer {
    endpoint: Endpoint,
    task: JoinHandle<()>,
}

impl AdbServer {
    pub fn endpoint(&self) -> &Endpoint {
        &self.endpoint
    }

    pub async fn shutdown(mut self) -> Result<()> {
        self.task.abort();
        let _ = (&mut self.task).await;
        self.endpoint.close().await;
        Ok(())
    }
}

impl Drop for AdbServer {
    fn drop(&mut self) {
        self.task.abort();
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

async fn open_tunnel(
    endpoint: &Endpoint,
    device: EndpointId,
) -> Result<(
    Connection,
    iroh::endpoint::SendStream,
    iroh::endpoint::RecvStream,
)> {
    let connection =
        tokio::time::timeout(Duration::from_secs(20), endpoint.connect(device, ALPN)).await??;
    let (mut send, mut recv) = connection.open_bi().await?;
    send.write_all(HEADER).await?;
    let mut ack = [0];
    tokio::time::timeout(Duration::from_secs(10), recv.read_exact(&mut ack)).await??;
    if ack != [1] {
        bail!("Phone rejected the ADB connection");
    }
    Ok((connection, send, recv))
}

pub struct ClientTunnel {
    endpoint: Endpoint,
    device: EndpointId,
    retry: tokio::sync::Mutex<RetryBackoff>,
    sessions: Semaphore,
}

impl ClientTunnel {
    pub fn new(endpoint: Endpoint, device: EndpointId) -> Self {
        Self {
            endpoint,
            device,
            retry: tokio::sync::Mutex::new(RetryBackoff::new()),
            sessions: Semaphore::new(MAX_PEER_CONNECTIONS),
        }
    }

    pub async fn forward(&self, tcp: TcpStream) -> Result<()> {
        let Ok(_permit) = self.sessions.try_acquire() else {
            return Ok(());
        };
        let Ok(mut retry) = self.retry.try_lock() else {
            return Ok(());
        };
        if !retry.ready(Instant::now()) {
            return Ok(());
        }
        let tunnel = match tokio::time::timeout(
            Duration::from_secs(30),
            open_tunnel(&self.endpoint, self.device),
        )
        .await
        {
            Ok(result) => result,
            Err(error) => Err(error.into()),
        };
        let (connection, send, recv) = match tunnel {
            Ok(tunnel) => {
                retry.succeeded(Instant::now());
                tunnel
            }
            Err(error) => {
                let untrusted = error.chain().any(|cause| matches!(cause.downcast_ref::<ConnectionError>(), Some(ConnectionError::ApplicationClosed(close)) if close.error_code == 1u32.into()));
                let delay = retry.failed(Instant::now(), untrusted);
                return Err(error.context(format!("Retrying in {}s", delay.as_secs())));
            }
        };
        drop(retry);
        let result = tokio::select! {
            result = pump(tcp, send, recv) => result,
            error = connection.closed() => Err(error.into()),
        };
        connection.close(0u32.into(), b"TCP connection closed");
        result
    }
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
    router: AdbServer,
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
            let router = protocol.spawn(endpoint);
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
                let peers = server.counters.active_peers();
                Ok(json!({
                    "running": true,
                    "adbReady": ready,
                    "relayReady": relays.iter().any(|relay| relay.is_connected()),
                    "deviceId": server.router.endpoint().id().to_string(),
                    "active": peers.values().sum::<usize>(),
                    "activePeers": peers.keys().map(ToString::to_string).collect::<Vec<_>>(),
                    "accepted": server.counters.accepted.load(Ordering::Relaxed),
                    "denied": server.counters.denied.load(Ordering::Relaxed),
                    "limited": server.counters.limited.load(Ordering::Relaxed),
                    "transportError": server.counters.last_error.lock().unwrap().clone()
                }))
            } else {
                Ok(json!({"running":false,"adbReady":false,"active":0,"activePeers":[]}))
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
