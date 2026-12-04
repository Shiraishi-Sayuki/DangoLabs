use anyhow::{Context, Result};
use clap::{Parser, Subcommand};
use dango_package::{no_progress, PackageConfig, PackageManager, Progress, Repository};
use std::path::PathBuf;
use std::sync::Arc;

#[derive(Parser)]
#[command(name = "dango", version, about = "DangoLabs bionic package manager")]
struct Cli {
    #[arg(long, global = true)]
    prefix: Option<PathBuf>,
    #[arg(long, global = true)]
    cache: Option<PathBuf>,
    #[arg(long, global = true)]
    repositories: Option<PathBuf>,
    #[arg(long, global = true)]
    json: bool,
    #[command(subcommand)]
    command: Command,
}

#[derive(Subcommand)]
enum Command {
    Install {
        package: String,
        #[arg(long)]
        constraint: Option<String>,
    },
    Remove {
        package: String,
    },
    Update,
    Upgrade,
    Search {
        query: Option<String>,
    },
    List,
    Info {
        package: String,
    },
}

fn main() -> Result<()> {
    let cli = Cli::parse();
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .context("HOME is not set")?;
    let prefix = cli
        .prefix
        .or_else(|| std::env::var_os("PREFIX").map(PathBuf::from))
        .unwrap_or_else(|| home.join(".dango/prefix"));
    let cache = cli.cache.unwrap_or_else(|| home.join(".dango/cache"));
    let repository_path = cli
        .repositories
        .unwrap_or_else(|| home.join(".dango/repositories.json"));
    let repositories: Vec<Repository> = if repository_path.exists() {
        let bytes = std::fs::read(&repository_path)
            .with_context(|| format!("Reading {}", repository_path.display()))?;
        serde_json::from_slice(&bytes)
            .with_context(|| format!("Parsing {}", repository_path.display()))?
    } else {
        Vec::new()
    };
    let manager = PackageManager::new(PackageConfig {
        prefix,
        cache,
        repositories,
    })?;
    let json = cli.json;
    let progress = if json {
        no_progress()
    } else {
        Arc::new(|event| match event {
            Progress::Refresh { repository } => eprintln!("Refreshing {repository}"),
            Progress::Resolving { package } => eprintln!("Resolving {package}"),
            Progress::Downloading {
                package,
                downloaded,
                total,
            } => eprintln!("\rDownloading {package}: {downloaded}/{total} bytes"),
            Progress::Installing { package } => eprintln!("\nInstalling {package}"),
            Progress::Complete { package } => eprintln!("Installed {package}"),
        }) as dango_package::ProgressCallback
    };
    let value = match cli.command {
        Command::Install {
            package,
            constraint,
        } => serde_json::to_value(manager.install(&package, constraint.as_deref(), progress)?)?,
        Command::Remove { package } => {
            manager.remove(&package)?;
            serde_json::json!({"removed": package})
        }
        Command::Update => serde_json::to_value(manager.update()?)?,
        Command::Upgrade => serde_json::to_value(manager.upgrade(progress)?)?,
        Command::Search { query } => {
            serde_json::to_value(manager.search(query.as_deref().unwrap_or(""))?)?
        }
        Command::List => serde_json::to_value(manager.list()?)?,
        Command::Info { package } => serde_json::to_value(manager.info(&package)?)?,
    };
    if json {
        println!("{}", serde_json::to_string(&value)?);
    } else {
        println!("{}", serde_json::to_string_pretty(&value)?);
    }
    Ok(())
}
