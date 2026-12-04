use anyhow::{Context, Result};
use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use clap::Parser;
use dango_package::Package;
use ed25519_dalek::{Signer, SigningKey};
use semver::Version;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::io::Read;
use std::path::{Path, PathBuf};
use walkdir::WalkDir;

#[derive(Parser)]
#[command(
    name = "dango-repo",
    about = "Build and sign a DangoLabs package repository"
)]
struct Args {
    #[arg(long)]
    input: PathBuf,
    #[arg(long)]
    key: PathBuf,
    #[arg(long)]
    output: Option<PathBuf>,
}

#[derive(Deserialize)]
struct SourceRepository {
    name: String,
    packages: Vec<SourcePackage>,
}

#[derive(Deserialize)]
struct SourcePackage {
    name: String,
    version: Version,
    description: String,
    #[serde(default)]
    dependencies: BTreeMap<String, String>,
    payload: PathBuf,
}

#[derive(Serialize)]
struct Index {
    format: u32,
    repository: String,
    packages: Vec<Package>,
}

fn main() -> Result<()> {
    let args = Args::parse();
    let output = args.output.unwrap_or_else(|| args.input.join("dist"));
    let source: SourceRepository =
        serde_json::from_slice(&std::fs::read(args.input.join("repository.json"))?)?;
    let key_bytes = BASE64
        .decode(std::fs::read_to_string(&args.key)?.trim())
        .context("Decoding signing key")?;
    let key_bytes: [u8; 32] = key_bytes
        .try_into()
        .map_err(|_| anyhow::anyhow!("Ed25519 secret key must contain 32 bytes"))?;
    let signing = SigningKey::from_bytes(&key_bytes);
    std::fs::create_dir_all(output.join("packages"))?;
    let mut packages = Vec::new();
    for package in source.packages {
        let relative = format!("packages/{}-{}.tar", package.name, package.version);
        let archive = output.join(&relative);
        create_archive(&args.input.join(&package.payload), &archive)?;
        let (sha256, size) = digest(&archive)?;
        packages.push(Package {
            name: package.name,
            version: package.version,
            description: package.description,
            dependencies: package.dependencies,
            url: relative,
            sha256,
            size,
            repository: source.name.clone(),
        });
    }
    packages.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| a.version.cmp(&b.version)));
    let index = serde_json::to_vec_pretty(&Index {
        format: 1,
        repository: source.name,
        packages,
    })?;
    std::fs::write(output.join("index.json"), &index)?;
    let signature = signing.sign(&index);
    std::fs::write(output.join("index.json.sig"), signature.to_bytes())?;
    std::fs::write(
        output.join("repository.pub"),
        BASE64.encode(signing.verifying_key().to_bytes()) + "\n",
    )?;
    println!("Signed repository written to {}", output.display());
    Ok(())
}

fn create_archive(source: &Path, destination: &Path) -> Result<()> {
    let file = std::fs::File::create(destination)?;
    let mut archive = tar::Builder::new(file);
    archive.mode(tar::HeaderMode::Deterministic);
    for entry in WalkDir::new(source).sort_by_file_name() {
        let entry = entry?;
        if !entry.file_type().is_file() {
            if !entry.file_type().is_dir() {
                anyhow::bail!(
                    "Only regular files and directories are allowed: {}",
                    entry.path().display()
                );
            }
            continue;
        }
        let relative = entry.path().strip_prefix(source)?;
        let metadata = entry.metadata()?;
        let mut header = tar::Header::new_gnu();
        header.set_path(relative)?;
        header.set_size(metadata.len());
        header.set_mode(if metadata.permissions().mode() & 0o111 != 0 {
            0o755
        } else {
            0o644
        });
        header.set_mtime(0);
        header.set_uid(0);
        header.set_gid(0);
        header.set_cksum();
        archive.append(&header, std::fs::File::open(entry.path())?)?;
    }
    archive.into_inner()?.sync_all()?;
    Ok(())
}

fn digest(path: &Path) -> Result<(String, u64)> {
    let mut file = std::fs::File::open(path)?;
    let mut hash = Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    let mut size = 0_u64;
    loop {
        let count = file.read(&mut buffer)?;
        if count == 0 {
            break;
        }
        hash.update(&buffer[..count]);
        size += count as u64;
    }
    Ok((hex::encode(hash.finalize()), size))
}

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;
#[cfg(not(unix))]
trait PermissionsMode {
    fn mode(&self) -> u32 {
        0o644
    }
}
#[cfg(not(unix))]
impl PermissionsMode for std::fs::Permissions {}
