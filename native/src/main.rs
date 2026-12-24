use anyhow::{Context, Result};
use clap::{Parser, Subcommand};
use iroh_adb::{
    AdbProtocol, ClientTunnel, MAX_PEER_CONNECTIONS, endpoint, identity, loopback_address,
    parse_peers,
};
use std::{
    path::PathBuf,
    sync::Arc,
    time::{Duration, Instant},
};
use tokio::{net::TcpListener, process::Command, task::JoinSet};

mod qr;

#[derive(Parser)]
#[command(
    version,
    about = "Reach Android by its Iroh device ID across changing networks"
)]
struct Args {
    #[arg(long, global = true)]
    state_dir: Option<PathBuf>,
    #[command(subcommand)]
    command: Action,
}

#[derive(Subcommand)]
enum Action {
    /// Print this computer's persistent public ID; add it to the phone's trusted computers.
    Identity(qr::Identity),
    /// Check authenticated Iroh reachability independently of the phone's ADB listener.
    Probe(qr::Device),
    /// Keep a local ADB tunnel available and reconnect ADB after outages.
    Connect {
        #[command(flatten)]
        target: qr::Device,
        #[arg(long, default_value = "127.0.0.1:5556")]
        listen: String,
        #[arg(long, default_value_t = 5037)]
        adb_server_port: u16,
        #[arg(long)]
        no_auto_adb: bool,
        /// Restore TCP ADB through this authorized USB device after a reboot.
        #[arg(long)]
        usb_serial: Option<String>,
        /// Port to enable through USB when no network ADB listener is configured.
        #[arg(long, default_value_t = 5555, value_parser = clap::value_parser!(u16).range(1..))]
        usb_adb_port: u16,
    },
    /// Run the phone-side protocol outside Android for diagnostics.
    Serve {
        #[arg(long, required = true)]
        trust: Vec<String>,
        #[arg(long, default_value_t = 5555)]
        adb_port: u16,
    },
}

#[tokio::main]
async fn main() -> Result<()> {
    let args = Args::parse();
    let directory = args.state_dir.unwrap_or_else(|| {
        std::env::var_os("XDG_CONFIG_HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                PathBuf::from(std::env::var_os("HOME").unwrap_or_default()).join(".config")
            })
            .join("iroh-adb")
    });
    let key = identity(&directory)?;
    match args.command {
        Action::Identity(options) => options.show(key.public())?,
        Action::Probe(target) => {
            let device = target.resolve()?;
            let endpoint = endpoint(key).await?;
            iroh_adb::probe(&endpoint, device).await?;
            println!("Phone is reachable over Iroh and trusts this computer.");
            endpoint.close().await;
        }
        Action::Connect {
            target,
            listen,
            adb_server_port,
            no_auto_adb,
            usb_serial,
            usb_adb_port,
        } => {
            let address = loopback_address(&listen)?;
            let device = target.resolve()?;
            let endpoint = endpoint(key).await?;
            let listener = TcpListener::bind(address)
                .await
                .context("Could not open local ADB port")?;
            eprintln!(
                "Computer ID: {}\nPhone ID: {device}\nADB: {address}",
                endpoint.id()
            );
            let reconnect = if no_auto_adb {
                None
            } else {
                Some(tokio::spawn(reconnect_adb(
                    address.to_string(),
                    adb_server_port,
                )))
            };
            let usb = usb_serial
                .map(|serial| tokio::spawn(restore_usb_adb(serial, usb_adb_port, adb_server_port)));
            let tunnel = Arc::new(ClientTunnel::new(endpoint.clone(), device));
            let mut connections = JoinSet::new();
            loop {
                tokio::select! {
                    result = listener.accept() => {
                        let (tcp, _) = result?;
                        if connections.len() >= MAX_PEER_CONNECTIONS { continue; }
                        let tunnel = tunnel.clone();
                        connections.spawn(async move { if let Err(error) = tunnel.forward(tcp).await { eprintln!("Tunnel: {error:#}"); } });
                    }
                    _ = connections.join_next(), if !connections.is_empty() => {}
                    _ = tokio::signal::ctrl_c() => break,
                }
            }
            if let Some(task) = reconnect {
                task.abort();
            }
            if let Some(task) = usb {
                task.abort();
            }
            endpoint.close().await;
        }
        Action::Serve { trust, adb_port } => {
            let protocol = AdbProtocol::new(parse_peers(&trust)?, adb_port)?;
            let router = protocol.spawn(endpoint(key).await?);
            println!("{}", router.endpoint().id());
            tokio::signal::ctrl_c().await?;
            router.shutdown().await?;
        }
    }
    Ok(())
}

async fn adb(args: &[&str], port: u16) -> Result<std::process::Output> {
    Ok(tokio::time::timeout(
        Duration::from_secs(12),
        Command::new("adb")
            .args(["-P", &port.to_string()])
            .args(args)
            .kill_on_drop(true)
            .output(),
    )
    .await??)
}

async fn reconnect_adb(address: String, port: u16) {
    let mut retry_at = Instant::now();
    loop {
        let state = adb(&["-s", &address, "get-state"], port).await;
        let connected = state.as_ref().is_ok_and(|output| {
            output.status.success() && String::from_utf8_lossy(&output.stdout).trim() == "device"
        });
        let unauthorized = state
            .as_ref()
            .is_ok_and(|output| String::from_utf8_lossy(&output.stderr).contains("unauthorized"));
        if connected {
            retry_at = Instant::now();
        } else if !unauthorized && Instant::now() >= retry_at {
            retry_at = Instant::now() + Duration::from_secs(30);
            let _ = adb(&["disconnect", &address], port).await;
            match adb(&["connect", &address], port).await {
                Ok(output) => eprintln!("{}", String::from_utf8_lossy(&output.stdout).trim()),
                Err(error) => eprintln!("ADB reconnect: {error:#}"),
            }
        }
        tokio::time::sleep(Duration::from_secs(5)).await;
    }
}

async fn restore_usb_adb(serial: String, tcp_port: u16, server_port: u16) {
    loop {
        let configured = adb(&["-s", &serial, "shell", "getprop service.adb.listen_addrs; getprop service.adb.tcp.port; getprop persist.adb.tcp.port"], server_port).await;
        if let Ok(output) = configured
            && output.status.success()
        {
            let output = String::from_utf8_lossy(&output.stdout);
            let mut lines = output.lines();
            let custom = !lines.next().unwrap_or_default().trim().is_empty();
            let service = lines.next().unwrap_or_default().trim();
            let persistent = lines.next().unwrap_or_default().trim();
            let current = if service.is_empty() {
                persistent
            } else {
                service
            };
            let enabled = current.parse::<u16>().is_ok_and(|port| port != 0);
            if !custom && !enabled {
                match adb(
                    &["-s", &serial, "tcpip", &tcp_port.to_string()],
                    server_port,
                )
                .await
                {
                    Ok(result) => eprintln!(
                        "USB ADB recovery: {}{}",
                        String::from_utf8_lossy(&result.stdout).trim(),
                        String::from_utf8_lossy(&result.stderr).trim()
                    ),
                    Err(error) => eprintln!("USB ADB recovery: {error:#}"),
                }
            }
        }
        tokio::time::sleep(Duration::from_secs(5)).await;
    }
}
