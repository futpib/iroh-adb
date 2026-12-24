use anyhow::Result;
use iroh::{
    Endpoint, SecretKey,
    address_lookup::memory::MemoryLookup,
    endpoint::{Connection, ConnectionError, presets::Minimal},
};
use iroh_adb::{ALPN, AdbProtocol, ClientTunnel, MAX_PEER_CONNECTIONS, SETUP_TIMEOUT};
use std::{
    collections::{HashMap, HashSet},
    sync::atomic::Ordering,
    time::Duration,
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
};

async fn local_endpoint() -> Result<Endpoint> {
    Ok(Endpoint::builder(Minimal)
        .secret_key(SecretKey::generate())
        .alpns(vec![ALPN.to_vec()])
        .transport_config(iroh_adb::transport_config())
        .bind()
        .await?)
}

async fn ping(client: &Endpoint, server: &iroh_adb::AdbServer) -> Result<()> {
    let connection = client.connect(server.endpoint().addr(), ALPN).await?;
    let (mut send, mut recv) = connection.open_bi().await?;
    send.write_all(b"PING").await?;
    send.finish()?;
    assert_eq!(recv.read_to_end(4).await?, b"PONG");
    Ok(())
}

async fn close_code(connection: &Connection) -> Result<u64> {
    match tokio::time::timeout(Duration::from_secs(3), connection.closed()).await? {
        ConnectionError::ApplicationClosed(close) => Ok(close.error_code.into_inner()),
        error => anyhow::bail!("Unexpected close: {error}"),
    }
}

#[tokio::test]
async fn peer_limit_preserves_other_computers_and_releases_closed_tunnels() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(10), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let busy = local_endpoint().await?;
        let healthy = local_endpoint().await?;
        let protocol = AdbProtocol::new(
            HashSet::from([busy.id(), healthy.id()]),
            backend.local_addr()?.port(),
        )?;
        let server = protocol.clone().spawn(local_endpoint().await?);
        let mut held = Vec::new();
        let mut sockets = Vec::new();
        for _ in 0..MAX_PEER_CONNECTIONS {
            let connection = busy.connect(server.endpoint().addr(), ALPN).await?;
            let (mut send, mut recv) = connection.open_bi().await?;
            send.write_all(b"ADB1").await?;
            let mut ack = [0];
            recv.read_exact(&mut ack).await?;
            sockets.push(backend.accept().await?.0);
            held.push((connection, send, recv));
        }
        let excess = busy.connect(server.endpoint().addr(), ALPN).await?;
        assert_eq!(close_code(&excess).await?, 3);
        ping(&healthy, &server).await?;
        assert_eq!(
            protocol.counters.active_peers(),
            HashMap::from([(busy.id(), MAX_PEER_CONNECTIONS)])
        );
        let (released, _, _) = held.pop().unwrap();
        released.close(0u32.into(), b"done");
        while protocol.counters.active_peers()[&busy.id()] == MAX_PEER_CONNECTIONS {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        ping(&busy, &server).await?;
        assert!(protocol.counters.limited.load(Ordering::Relaxed) >= 1);
        server.shutdown().await?;
        assert!(protocol.counters.active_peers().is_empty());
        busy.close().await;
        healthy.close().await;
        Ok::<_, anyhow::Error>(())
    })
    .await?
}

#[tokio::test]
async fn slow_header_expires_before_reaching_adb_and_releases_capacity() -> Result<()> {
    tokio::time::timeout(SETUP_TIMEOUT + Duration::from_secs(5), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let client = local_endpoint().await?;
        let protocol = AdbProtocol::new(HashSet::from([client.id()]), backend.local_addr()?.port())?;
        let server = protocol.spawn(local_endpoint().await?);
        let connection = client.connect(server.endpoint().addr(), ALPN).await?;
        let (mut send, _recv) = connection.open_bi().await?;
        send.write_all(b"A").await?;
        let error = connection.closed().await;
        assert!(matches!(error, ConnectionError::ApplicationClosed(close) if close.error_code == 2u32.into()));
        assert!(tokio::time::timeout(Duration::from_millis(100), backend.accept()).await.is_err());
        ping(&client, &server).await?;
        server.shutdown().await?;
        client.close().await;
        Ok::<_, anyhow::Error>(())
    }).await?
}

#[tokio::test]
async fn local_reconnect_storm_shares_trust_rejection_backoff() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(10), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let client = local_endpoint().await?;
        let protocol = AdbProtocol::new(
            HashSet::from([SecretKey::generate().public()]),
            backend.local_addr()?.port(),
        )?;
        let server = protocol.clone().spawn(local_endpoint().await?);
        let lookup = MemoryLookup::new();
        lookup.add_endpoint_info(server.endpoint().addr());
        client.address_lookup().unwrap().add(lookup);
        let tunnel = ClientTunnel::new(client.clone(), server.endpoint().id());
        let local = TcpListener::bind("127.0.0.1:0").await?;
        let mut failures = Vec::new();
        for _ in 0..100 {
            let tcp = TcpStream::connect(local.local_addr()?).await?;
            let (_accepted, _) = local.accept().await?;
            if let Err(error) = tunnel.forward(tcp).await {
                failures.push(format!("{error:#}"));
            }
        }
        assert_eq!(failures.len(), 1, "{failures:?}");
        assert!(failures[0].contains("Retrying in 30s"), "{failures:?}");
        assert_eq!(protocol.counters.denied.load(Ordering::Relaxed), 1);
        assert_eq!(protocol.counters.accepted.load(Ordering::Relaxed), 0);
        server.shutdown().await?;
        client.close().await;
        Ok::<_, anyhow::Error>(())
    })
    .await?
}

#[tokio::test]
async fn total_connection_limit_is_shared_across_trusted_computers() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(10), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let mut clients = Vec::new();
        for _ in 0..5 {
            clients.push(local_endpoint().await?);
        }
        let protocol = AdbProtocol::new(
            clients.iter().map(Endpoint::id).collect(),
            backend.local_addr()?.port(),
        )?;
        let server = protocol.clone().spawn(local_endpoint().await?);
        let mut held = Vec::new();
        for client in &clients[..4] {
            for _ in 0..MAX_PEER_CONNECTIONS {
                let connection = client.connect(server.endpoint().addr(), ALPN).await?;
                let (mut send, mut recv) = connection.open_bi().await?;
                send.write_all(b"ADB1").await?;
                let mut ack = [0];
                recv.read_exact(&mut ack).await?;
                held.push((connection, send, recv, backend.accept().await?.0));
            }
        }
        assert_eq!(held.len(), iroh_adb::MAX_CONNECTIONS);
        assert_eq!(
            protocol.counters.active_peers(),
            clients[..4]
                .iter()
                .map(|client| (client.id(), MAX_PEER_CONNECTIONS))
                .collect()
        );
        let excess = clients[4].connect(server.endpoint().addr(), ALPN).await?;
        assert_eq!(close_code(&excess).await?, 3);
        let (released, _, _, _tcp) = held.pop().unwrap();
        released.close(0u32.into(), b"done");
        while protocol.counters.active_peers().values().sum::<usize>() == iroh_adb::MAX_CONNECTIONS
        {
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        ping(&clients[4], &server).await?;
        server.shutdown().await?;
        for client in clients {
            client.close().await;
        }
        Ok::<_, anyhow::Error>(())
    })
    .await?
}

#[tokio::test]
async fn incoming_flood_is_limited_while_an_established_tunnel_keeps_working() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(15), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let client = local_endpoint().await?;
        let stranger = local_endpoint().await?;
        let protocol =
            AdbProtocol::new(HashSet::from([client.id()]), backend.local_addr()?.port())?;
        let server = protocol.clone().spawn(local_endpoint().await?);
        let connection = client.connect(server.endpoint().addr(), ALPN).await?;
        let (mut send, mut recv) = connection.open_bi().await?;
        send.write_all(b"ADB1").await?;
        let mut ack = [0];
        recv.read_exact(&mut ack).await?;
        let (mut tcp, _) = backend.accept().await?;
        let mut flood = tokio::task::JoinSet::new();
        for _ in 0..100 {
            let stranger = stranger.clone();
            let addr = server.endpoint().addr();
            flood.spawn(async move {
                let _ = tokio::time::timeout(Duration::from_secs(2), async {
                    if let Ok(connection) = stranger.connect(addr, ALPN).await {
                        connection.closed().await;
                    }
                })
                .await;
            });
        }
        for _ in 0..10 {
            send.write_all(b"live").await?;
            let mut bytes = [0; 4];
            tcp.read_exact(&mut bytes).await?;
            assert_eq!(&bytes, b"live");
            tcp.write_all(b"okay").await?;
            recv.read_exact(&mut bytes).await?;
            assert_eq!(&bytes, b"okay");
        }
        while flood.join_next().await.is_some() {}
        assert!(protocol.counters.limited.load(Ordering::Relaxed) > 0);
        assert_eq!(protocol.counters.accepted.load(Ordering::Relaxed), 1);
        assert!(
            tokio::time::timeout(Duration::from_millis(100), backend.accept())
                .await
                .is_err()
        );
        tokio::time::sleep(Duration::from_secs(2)).await;
        ping(&client, &server).await?;
        server.shutdown().await?;
        client.close().await;
        stranger.close().await;
        Ok::<_, anyhow::Error>(())
    })
    .await?
}

#[tokio::test]
async fn trusted_transport_preserves_large_payload_and_half_close() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(15), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let client = local_endpoint().await?;
        let protocol =
            AdbProtocol::new(HashSet::from([client.id()]), backend.local_addr()?.port())?;
        let server = protocol.clone().spawn(local_endpoint().await?);
        let echo = tokio::spawn(async move {
            let (mut tcp, _) = backend.accept().await?;
            let mut body = Vec::new();
            tcp.read_to_end(&mut body).await?;
            tcp.write_all(&body).await?;
            tcp.shutdown().await?;
            Ok::<_, anyhow::Error>(())
        });
        let connection = client.connect(server.endpoint().addr(), ALPN).await?;
        let (mut send, mut recv) = connection.open_bi().await?;
        send.write_all(b"ADB1").await?;
        let mut ack = [0];
        recv.read_exact(&mut ack).await?;
        assert_eq!(ack, [1]);
        let payload: Vec<u8> = (0..1_048_576).map(|i| (i % 251) as u8).collect();
        send.write_all(&payload).await?;
        send.finish()?;
        assert_eq!(recv.read_to_end(payload.len() + 1).await?, payload);
        echo.await??;
        assert_eq!(
            protocol
                .counters
                .accepted
                .load(std::sync::atomic::Ordering::Relaxed),
            1
        );
        server.shutdown().await?;
        client.close().await;
        Ok::<_, anyhow::Error>(())
    })
    .await??;
    Ok(())
}

#[tokio::test]
async fn untrusted_peer_cannot_reach_the_adb_socket() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(15), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let client = local_endpoint().await?;
        let protocol = AdbProtocol::new(
            HashSet::from([SecretKey::generate().public()]),
            backend.local_addr()?.port(),
        )?;
        let server = protocol.clone().spawn(local_endpoint().await?);
        let attempt = async {
            let connection = client.connect(server.endpoint().addr(), ALPN).await?;
            let (mut send, mut recv) = connection.open_bi().await?;
            send.write_all(b"ADB1").await?;
            let mut ack = [0];
            recv.read_exact(&mut ack).await?;
            Ok::<_, anyhow::Error>(())
        }
        .await;
        assert!(attempt.is_err());
        assert!(
            tokio::time::timeout(Duration::from_millis(250), backend.accept())
                .await
                .is_err()
        );
        assert_eq!(
            protocol
                .counters
                .denied
                .load(std::sync::atomic::Ordering::Relaxed),
            1
        );
        server.shutdown().await?;
        client.close().await;
        Ok::<_, anyhow::Error>(())
    })
    .await??;
    Ok(())
}

#[tokio::test]
async fn reachability_probe_does_not_require_an_adb_listener() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(15), async {
        let client = local_endpoint().await?;
        let unused = TcpListener::bind("127.0.0.1:0").await?;
        let port = unused.local_addr()?.port();
        drop(unused);
        let protocol = AdbProtocol::new(HashSet::from([client.id()]), port)?;
        let server = protocol.spawn(local_endpoint().await?);
        let connection = client.connect(server.endpoint().addr(), ALPN).await?;
        let (mut send, mut recv) = connection.open_bi().await?;
        send.write_all(b"PING").await?;
        send.finish()?;
        assert_eq!(recv.read_to_end(4).await?, b"PONG");
        client.close().await;
        server.shutdown().await?;
        Ok::<_, anyhow::Error>(())
    })
    .await??;
    Ok(())
}
