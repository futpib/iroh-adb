use std::process::Command;

#[test]
fn qr_output_keeps_the_script_identity_and_preserves_existing_files() {
    let state = tempfile::tempdir().unwrap();
    let png = state.path().join("computer.png");
    let mut identity = Command::new(env!("CARGO_BIN_EXE_iroh-adb"));
    identity
        .arg("--state-dir")
        .arg(state.path())
        .arg("identity");
    let plain = identity.output().unwrap();
    assert!(plain.status.success());
    let id = std::str::from_utf8(&plain.stdout).unwrap();
    assert_eq!(id.len(), 65);
    assert!(id.trim_end().parse::<iroh::EndpointId>().is_ok());
    let qr = identity
        .arg("--qr")
        .arg("--qr-file")
        .arg(&png)
        .output()
        .unwrap();
    assert!(qr.status.success());
    assert!(qr.stdout.ends_with(&plain.stdout));
    assert!(std::str::from_utf8(&qr.stdout).unwrap().contains('█'));
    assert!(
        std::fs::read(&png)
            .unwrap()
            .starts_with(b"\x89PNG\r\n\x1a\n")
    );
    std::fs::write(&png, "keep").unwrap();
    assert!(!identity.output().unwrap().status.success());
    assert_eq!(std::fs::read(&png).unwrap(), b"keep");
}
