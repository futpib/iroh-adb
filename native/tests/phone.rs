use anyhow::{Context, Result};
use iroh::endpoint::ConnectionError;
use iroh_adb::{ALPN, MAX_PEER_CONNECTIONS, endpoint, identity, probe};
use std::{path::PathBuf, time::Duration};

#[tokio::test]
#[ignore = "requires IROH_ADB_TEST_PHONE and IROH_ADB_TEST_STATE with a trusted identity"]
async fn phone_rejects_excess_setup_and_recovers_without_restart() -> Result<()> {
    tokio::time::timeout(Duration::from_secs(45), async {
        let device = std::env::var("IROH_ADB_TEST_PHONE")?.parse()?;
        let state = PathBuf::from(std::env::var("IROH_ADB_TEST_STATE")?);
        anyhow::ensure!(state.join("identity.key").is_file(), "Use an existing trusted identity");
        let client = endpoint(identity(&state)?).await?;
        probe(&client, device).await.context("Initial trusted probe")?;
        let mut held = Vec::new();
        let mut limited = 0;
        for _ in 0..MAX_PEER_CONNECTIONS + 1 {
            let connection = client.connect(device, ALPN).await?;
            let setup = async {
                let (mut send, mut recv) = connection.open_bi().await?;
                send.write_all(b"P").await?;
                let mut byte = [0];
                match tokio::time::timeout(Duration::from_millis(150), recv.read_exact(&mut byte)).await {
                    Err(_) => Ok((send, recv)),
                    Ok(result) => { result?; anyhow::bail!("Incomplete header unexpectedly accepted"); }
                }
            }.await;
            match setup {
                Ok((send, recv)) => held.push((connection, send, recv)),
                Err(_) => {
                    let error = connection.closed().await;
                    anyhow::ensure!(matches!(error, ConnectionError::ApplicationClosed(ref close) if close.error_code == 3u32.into()), "Expected connection limit: {error}");
                    limited += 1;
                }
            }
        }
        anyhow::ensure!(!held.is_empty(), "No setup slots available at start");
        anyhow::ensure!(limited > 0, "Phone did not enforce the connection limit");
        for (connection, _, _) in held { connection.close(0u32.into(), b"test complete"); }
        tokio::time::sleep(Duration::from_secs(2)).await;
        probe(&client, device).await.context("Trusted probe after slot release")?;
        client.close().await;
        Ok::<_, anyhow::Error>(())
    }).await?
}
