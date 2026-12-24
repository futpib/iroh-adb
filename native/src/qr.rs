use anyhow::{Context, Result, ensure};
use iroh::EndpointId;
use qrcode::{Color, QrCode, render::unicode::Dense1x2};
use std::{
    fs::File,
    io::{IsTerminal, stdout},
    path::{Path, PathBuf},
    process::Command,
};

#[derive(clap::Args)]
pub struct Identity {
    /// Show a QR code even when output is redirected.
    #[arg(long)]
    qr: bool,
    /// Save the computer QR code as a new PNG file.
    #[arg(long, value_name = "PNG")]
    qr_file: Option<PathBuf>,
}

impl Identity {
    pub fn show(self, id: EndpointId) -> Result<()> {
        let terminal = stdout().is_terminal();
        let show = self.qr || (terminal && self.qr_file.is_none());
        if show || self.qr_file.is_some() {
            let code = QrCode::new(format!("iroh-adb:computer:{id}"))?;
            if let Some(path) = self.qr_file {
                save_png(&code, &path)
                    .with_context(|| format!("Could not save {}", path.display()))?;
            }
            if show {
                for line in code.render::<Dense1x2>().build().lines() {
                    if terminal {
                        // Fill solid modules with the cell background to avoid gaps between glyphs.
                        let line = line.replace('█', "\x1b[40m \x1b[107m");
                        println!("\x1b[30;107m{line}\x1b[0m");
                    } else {
                        println!("{line}");
                    }
                }
            }
        }
        println!("{id}");
        Ok(())
    }
}

fn save_png(code: &QrCode, path: &Path) -> Result<()> {
    let scale = 12;
    let size = (code.width() + 8) * scale;
    let mut pixels = vec![255; size * size];
    for y in 0..code.width() {
        for x in 0..code.width() {
            if code[(x, y)] == Color::Dark {
                let offset = ((y + 4) * size + (x + 4)) * scale;
                for row in 0..scale {
                    let start = offset + row * size;
                    pixels[start..start + scale].fill(0);
                }
            }
        }
    }
    let file = File::create_new(path)?;
    let mut writer = png::Encoder::new(file, size as u32, size as u32).write_header()?;
    writer.write_image_data(&pixels)?;
    writer.finish()?;
    Ok(())
}

#[derive(clap::Args)]
#[group(required = true, multiple = false)]
pub struct Device {
    /// Device ID from the Android app.
    device: Option<EndpointId>,
    /// Scan the device QR with a webcam (zbarcam) or from an image (zbarimg).
    #[arg(long, value_name = "IMAGE")]
    qr: Option<Option<PathBuf>>,
}

impl Device {
    pub fn resolve(self) -> Result<EndpointId> {
        if let Some(id) = self.device {
            return Ok(id);
        }
        let image = self.qr.flatten();
        let tool = if image.is_some() {
            "zbarimg"
        } else {
            "zbarcam"
        };
        let mut command = Command::new(tool);
        command.args([
            "--quiet",
            "--raw",
            "--nodbus",
            "-Sdisable",
            "-Sqrcode.enable",
        ]);
        if let Some(path) = image {
            command.arg(path.canonicalize().context("Could not open QR image")?);
        } else {
            eprintln!("Show the device QR code to the camera. Press Ctrl+C to cancel.");
            command.arg("--oneshot");
            if cfg!(target_os = "linux") && std::env::var_os("DISPLAY").is_none_or(|v| v.is_empty())
            {
                command.arg("--nodisplay");
            }
        }
        let output = command.output().with_context(|| {
            format!("Could not run {tool}. Install ZBar or enter the device ID directly")
        })?;
        ensure!(output.status.success(), "{tool} could not read a QR code");
        let payload = std::str::from_utf8(&output.stdout).context("Invalid QR data")?;
        parse_device(payload.trim_end_matches(['\r', '\n']))
    }
}

fn parse_device(payload: &str) -> Result<EndpointId> {
    let id = payload
        .strip_prefix("iroh-adb:device:")
        .context("Expected a device QR code from Iroh ADB → This device")?;
    ensure!(
        id.len() == 64 && id.bytes().all(|b| b.is_ascii_hexdigit()),
        "Expected a single Iroh ADB device ID"
    );
    id.parse().context("Invalid device ID")
}

#[cfg(test)]
mod tests {
    use super::*;
    use clap::Parser;

    #[test]
    fn require_exactly_one_device_source() {
        let id = iroh::SecretKey::generate().public().to_string();
        for command in ["connect", "probe"] {
            let parse = |args: &[&str]| {
                crate::Args::try_parse_from(
                    ["iroh-adb", command]
                        .into_iter()
                        .chain(args.iter().copied()),
                )
            };
            assert!(parse(&[&id]).is_ok());
            assert!(parse(&["--qr"]).is_ok());
            assert!(parse(&["--qr", "phone.png"]).is_ok());
            assert!(parse(&[]).is_err());
            assert!(parse(&[&id, "--qr"]).is_err());
        }
    }

    #[test]
    fn only_one_device_code_is_a_target() {
        let id = iroh::SecretKey::generate().public();
        let code = format!("iroh-adb:device:{id}");
        assert_eq!(parse_device(&code).unwrap(), id);
        for bad in [
            id.to_string(),
            format!("iroh-adb:computer:{id}"),
            format!("iroh-adb:device:{}", "g".repeat(64)),
            format!("{code}\n{code}"),
            format!("{code} --usb-serial foo"),
            "iroh-adb:device:abc".into(),
        ] {
            assert!(parse_device(&bad).is_err());
        }
    }
}
