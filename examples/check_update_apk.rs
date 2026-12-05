//! Check whether two signed APKs are compatible with a Quiet release update.
use anyhow::{ensure, Context, Result};
use std::{
    path::{Path, PathBuf},
    process::Command,
};

#[derive(Debug)]
struct Apk {
    application_id: String,
    version_code: u32,
    signer_sha256: String,
}

fn stdout(command: &mut Command) -> Result<String> {
    let output = command
        .output()
        .with_context(|| format!("run {command:?}"))?;
    ensure!(
        output.status.success(),
        "{command:?}: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    Ok(String::from_utf8(output.stdout)?)
}

fn package_field<'a>(badging: &'a str, field: &str) -> Result<&'a str> {
    let line = badging
        .lines()
        .find(|line| line.starts_with("package: "))
        .context("APK badging has no package line")?;
    let (_, value) = line
        .split_once(&format!(" {field}='"))
        .with_context(|| format!("APK badging has no {field}"))?;
    value
        .split_once('\'')
        .map(|(value, _)| value)
        .context("unterminated field")
}

fn inspect(build_tools: &Path, path: &Path) -> Result<Apk> {
    let badging = stdout(
        Command::new(build_tools.join("aapt2"))
            .args(["dump", "badging"])
            .arg(path),
    )?;
    let verified = stdout(
        Command::new(build_tools.join("apksigner"))
            .args(["verify", "--print-certs"])
            .arg(path),
    )?;
    let mut signers = verified.lines().filter_map(|line| {
        let (prefix, digest) = line.split_once(" certificate SHA-256 digest: ")?;
        prefix.strip_prefix("Signer #")?.parse::<u32>().ok()?;
        Some(digest.trim())
    });
    let signer = signers.next().context("missing APK signer certificate")?;
    ensure!(signers.next().is_none(), "expected a single Quiet signer");
    ensure!(
        signer.len() == 64 && signer.bytes().all(|b| b.is_ascii_hexdigit()),
        "malformed signer digest"
    );
    Ok(Apk {
        application_id: package_field(&badging, "name")?.to_owned(),
        version_code: package_field(&badging, "versionCode")?.parse()?,
        signer_sha256: signer.to_ascii_lowercase(),
    })
}

fn check(old: &Apk, candidate: &Apk) -> Result<()> {
    ensure!(
        old.application_id == "dev.quiet.launcher"
            && candidate.application_id == old.application_id,
        "Quiet release package mismatch: {} -> {}",
        old.application_id,
        candidate.application_id
    );
    ensure!(
        old.signer_sha256 == candidate.signer_sha256,
        "signing certificates differ"
    );
    ensure!(
        candidate.version_code > old.version_code,
        "candidate versionCode {} must exceed {}",
        candidate.version_code,
        old.version_code
    );
    Ok(())
}

fn main() -> Result<()> {
    let args: Vec<PathBuf> = std::env::args_os().skip(1).map(PathBuf::from).collect();
    let [build_tools, old_path, candidate_path] = args.as_slice() else {
        anyhow::bail!("usage: check_update_apk <build-tools-dir> <old.apk> <candidate.apk>");
    };
    let old = inspect(build_tools, old_path).context("inspect update source")?;
    let candidate = inspect(build_tools, candidate_path).context("inspect update candidate")?;
    check(&old, &candidate)?;
    println!(
        "PASS package {} versionCode {} -> {} and signer SHA-256 {}",
        old.application_id, old.version_code, candidate.version_code, old.signer_sha256,
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(version_code: u32) -> Apk {
        Apk {
            application_id: "dev.quiet.launcher".into(),
            version_code,
            signer_sha256: "a".repeat(64),
        }
    }

    #[test]
    fn checks_strict_version_progression() {
        let old = release(16778242);
        assert!(check(&old, &release(16778243)).is_ok());
        assert!(check(&old, &release(16778242)).is_err());
        assert!(check(&old, &release(16778241)).is_err());
    }

    #[test]
    fn rejects_other_packages_and_signers() {
        let old = release(16778242);
        let mut candidate = release(16778243);
        candidate.application_id.push_str(".prototype");
        assert!(check(&old, &candidate).is_err());
        candidate.application_id = old.application_id.clone();
        candidate.signer_sha256 = "b".repeat(64);
        assert!(check(&old, &candidate).is_err());
    }
}
