use anyhow::Result;
use iroh::{Endpoint, SecretKey, endpoint::presets::Minimal, protocol::Router};
use iroh_adb::{ALPN, AdbProtocol};
use std::{collections::HashSet, time::Duration};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::TcpListener,
};

async fn local_endpoint() -> Result<Endpoint> {
    Ok(Endpoint::builder(Minimal)
        .secret_key(SecretKey::generate())
        .alpns(vec![ALPN.to_vec()])
        .bind()
        .await?)
}

#[tokio::test]
async fn trusted_transport_preserves_large_payload_and_half_close() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(15), async {
        let backend = TcpListener::bind("127.0.0.1:0").await?;
        let client = local_endpoint().await?;
        let protocol =
            AdbProtocol::new(HashSet::from([client.id()]), backend.local_addr()?.port())?;
        let server = Router::builder(local_endpoint().await?)
            .accept(ALPN, protocol.clone())
            .spawn();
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
        let server = Router::builder(local_endpoint().await?)
            .accept(ALPN, protocol.clone())
            .spawn();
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
        let server = Router::builder(local_endpoint().await?)
            .accept(ALPN, protocol)
            .spawn();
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
