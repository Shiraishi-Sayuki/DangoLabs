use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use fs2::FileExt;
use semver::{Version, VersionReq};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::fs;
use std::io::{Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum PackageError {
    #[error("Package I/O failed for {path}: {source}")]
    Io {
        path: PathBuf,
        #[source]
        source: std::io::Error,
    },
    #[error("Network request failed: {0}")]
    Network(String),
    #[error("Invalid repository {repository}: {message}")]
    Repository { repository: String, message: String },
    #[error("Repository {0} has an invalid signature or key")]
    InvalidSignature(String),
    #[error("SHA-256 mismatch for {0}")]
    Checksum(String),
    #[error("Package {0} was not found or no version satisfies the constraints")]
    NotFound(String),
    #[error("Dependency resolution failed for {0}")]
    Dependency(String),
    #[error("Unsafe archive path: {0}")]
    UnsafePath(String),
    #[error("Package file conflict: {0}")]
    Conflict(String),
    #[error("{0} is required by installed packages: {1}")]
    Required(String, String),
    #[error("Package {0} is not installed")]
    NotInstalled(String),
    #[error("Invalid version constraint: {0}")]
    Constraint(String),
    #[error("Package state is invalid: {0}")]
    State(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Repository {
    pub name: String,
    pub url: String,
    /// Base64-encoded Ed25519 public key (32 bytes).
    pub public_key: String,
}

#[derive(Debug, Clone)]
pub struct PackageConfig {
    pub prefix: PathBuf,
    pub cache: PathBuf,
    pub repositories: Vec<Repository>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Package {
    pub name: String,
    pub version: Version,
    pub description: String,
    #[serde(default)]
    pub dependencies: BTreeMap<String, String>,
    pub url: String,
    pub sha256: String,
    pub size: u64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub repository: String,
}

#[derive(Debug, Serialize, Deserialize)]
struct Index {
    format: u32,
    repository: String,
    packages: Vec<Package>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct InstalledPackage {
    pub name: String,
    pub version: Version,
    pub repository: String,
    #[serde(default)]
    pub dependencies: BTreeMap<String, String>,
    pub files: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Progress {
    Refresh {
        repository: String,
    },
    Resolving {
        package: String,
    },
    Downloading {
        package: String,
        downloaded: u64,
        total: u64,
    },
    Installing {
        package: String,
    },
    Complete {
        package: String,
    },
}

pub type ProgressCallback = Arc<dyn Fn(Progress) + Send + Sync>;

#[derive(Default, Serialize, Deserialize)]
struct State {
    #[serde(default)]
    packages: BTreeMap<String, InstalledPackage>,
}

pub struct PackageManager {
    config: PackageConfig,
}

impl PackageManager {
    pub fn new(config: PackageConfig) -> Result<Self, PackageError> {
        if config.prefix.as_os_str().is_empty() || config.cache.as_os_str().is_empty() {
            return Err(PackageError::State(
                "PREFIX and cache paths are required".into(),
            ));
        }
        fs::create_dir_all(&config.prefix).map_err(|source| io(&config.prefix, source))?;
        fs::create_dir_all(&config.cache).map_err(|source| io(&config.cache, source))?;
        Ok(Self { config })
    }

    fn state_dir(&self) -> PathBuf {
        self.config.prefix.join(".dango")
    }

    fn state_path(&self) -> PathBuf {
        self.state_dir().join("installed.json")
    }

    fn lock(&self) -> Result<fs::File, PackageError> {
        fs::create_dir_all(self.state_dir()).map_err(|source| io(&self.state_dir(), source))?;
        let path = self.state_dir().join("lock");
        let file = fs::OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .open(&path)
            .map_err(|source| io(&path, source))?;
        file.lock_exclusive().map_err(|source| io(&path, source))?;
        Ok(file)
    }

    fn read_state(&self) -> Result<State, PackageError> {
        let path = self.state_path();
        if !path.exists() {
            return Ok(State::default());
        }
        let bytes = fs::read(&path).map_err(|source| io(&path, source))?;
        serde_json::from_slice(&bytes).map_err(|error| PackageError::State(error.to_string()))
    }

    fn write_state(&self, state: &State) -> Result<(), PackageError> {
        fs::create_dir_all(self.state_dir()).map_err(|source| io(&self.state_dir(), source))?;
        let path = self.state_path();
        let temporary = path.with_extension("json.tmp");
        let bytes = serde_json::to_vec_pretty(state)
            .map_err(|error| PackageError::State(error.to_string()))?;
        let mut file = fs::File::create(&temporary).map_err(|source| io(&temporary, source))?;
        file.write_all(&bytes)
            .map_err(|source| io(&temporary, source))?;
        file.sync_all().map_err(|source| io(&temporary, source))?;
        fs::rename(&temporary, &path).map_err(|source| io(&path, source))
    }

    fn load_indices(&self, progress: &ProgressCallback) -> Result<Vec<Package>, PackageError> {
        let mut packages = Vec::new();
        for repository in &self.config.repositories {
            progress(Progress::Refresh {
                repository: repository.name.clone(),
            });
            let base = repository.url.trim_end_matches('/');
            let bytes = read_url(&format!("{base}/index.json"), None)?;
            let signature_bytes = read_url(&format!("{base}/index.json.sig"), None)?;
            let key_bytes = BASE64
                .decode(repository.public_key.trim())
                .map_err(|error| PackageError::Repository {
                    repository: repository.name.clone(),
                    message: format!("Invalid public key: {error}"),
                })?;
            let key_bytes: [u8; 32] = key_bytes
                .try_into()
                .map_err(|_| PackageError::InvalidSignature(repository.name.clone()))?;
            let key = VerifyingKey::from_bytes(&key_bytes)
                .map_err(|_| PackageError::InvalidSignature(repository.name.clone()))?;
            let signature_bytes: [u8; 64] = signature_bytes
                .try_into()
                .map_err(|_| PackageError::InvalidSignature(repository.name.clone()))?;
            key.verify(&bytes, &Signature::from_bytes(&signature_bytes))
                .map_err(|_| PackageError::InvalidSignature(repository.name.clone()))?;
            let index: Index =
                serde_json::from_slice(&bytes).map_err(|error| PackageError::Repository {
                    repository: repository.name.clone(),
                    message: error.to_string(),
                })?;
            if index.format != 1 || index.repository != repository.name {
                return Err(PackageError::Repository {
                    repository: repository.name.clone(),
                    message: "Unsupported format or repository name mismatch".into(),
                });
            }
            for mut package in index.packages {
                validate_name(&package.name)?;
                if hex::decode(&package.sha256)
                    .ok()
                    .filter(|hash| hash.len() == 32)
                    .is_none()
                {
                    return Err(PackageError::Repository {
                        repository: repository.name.clone(),
                        message: format!("{} has an invalid SHA-256", package.name),
                    });
                }
                for (dependency, requirement) in &package.dependencies {
                    validate_name(dependency).map_err(|_| PackageError::Repository {
                        repository: repository.name.clone(),
                        message: format!(
                            "{} has an invalid dependency name: {dependency}",
                            package.name
                        ),
                    })?;
                    VersionReq::parse(requirement).map_err(|error| {
                        PackageError::Repository {
                            repository: repository.name.clone(),
                            message: format!(
                                "{} dependency {dependency} has an invalid version constraint {requirement:?}: {error}",
                                package.name
                            ),
                        }
                    })?;
                }
                package.repository = repository.name.clone();
                if url::Url::parse(&package.url).is_err() {
                    package.url = format!("{base}/{}", package.url.trim_start_matches('/'));
                }
                packages.push(package);
            }
        }
        Ok(packages)
    }

    pub fn search(&self, query: &str) -> Result<Vec<Package>, PackageError> {
        let query = query.to_lowercase();
        let mut packages: Vec<_> = self
            .load_indices(&no_progress())?
            .into_iter()
            .filter(|package| {
                query.is_empty()
                    || package.name.to_lowercase().contains(&query)
                    || package.description.to_lowercase().contains(&query)
            })
            .collect();
        packages.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| b.version.cmp(&a.version)));
        Ok(packages)
    }

    pub fn info(&self, name: &str) -> Result<Vec<Package>, PackageError> {
        let mut packages: Vec<_> = self
            .load_indices(&no_progress())?
            .into_iter()
            .filter(|package| package.name == name)
            .collect();
        packages.sort_by(|a, b| b.version.cmp(&a.version));
        Ok(packages)
    }

    pub fn list(&self) -> Result<Vec<InstalledPackage>, PackageError> {
        let _lock = self.lock()?;
        Ok(self.read_state()?.packages.into_values().collect())
    }

    pub fn install(
        &self,
        name: &str,
        constraint: Option<&str>,
        progress: ProgressCallback,
    ) -> Result<Vec<InstalledPackage>, PackageError> {
        validate_name(name)?;
        let constraint = VersionReq::parse(constraint.unwrap_or("*"))
            .map_err(|error| PackageError::Constraint(error.to_string()))?;
        let packages = self.load_indices(&progress)?;
        progress(Progress::Resolving {
            package: name.into(),
        });
        let mut constraints = BTreeMap::new();
        let mut selected = BTreeMap::new();
        resolve(name, constraint, &packages, &mut constraints, &mut selected)?;
        let _lock = self.lock()?;
        let state = self.read_state()?;
        let mut by_key: HashMap<(String, Version), Package> = packages
            .into_iter()
            .map(|package| ((package.name.clone(), package.version.clone()), package))
            .collect();
        let selected_packages: Vec<Package> = selected
            .into_iter()
            .filter_map(|(name, version)| by_key.remove(&(name, version)))
            .collect();
        validate_final_graph(&state, &selected_packages)?;
        self.install_selected(selected_packages, state, progress)
    }

    fn install_selected(
        &self,
        mut packages: Vec<Package>,
        mut state: State,
        progress: ProgressCallback,
    ) -> Result<Vec<InstalledPackage>, PackageError> {
        packages.sort_by(|a, b| a.name.cmp(&b.name));
        packages.retain(|package| {
            state.packages.get(&package.name).map(|old| &old.version) != Some(&package.version)
        });
        if packages.is_empty() {
            return Ok(Vec::new());
        }
        let transaction_id = format!("{}-{}", std::process::id(), unique_suffix());
        let root = self.state_dir().join("transactions").join(&transaction_id);
        let staging = root.join("staging");
        let backup = root.join("backup");
        fs::create_dir_all(&staging).map_err(|source| io(&staging, source))?;
        fs::create_dir_all(&backup).map_err(|source| io(&backup, source))?;
        let result = self.apply_transaction(&packages, &mut state, &staging, &backup, &progress);
        let _ = fs::remove_dir_all(&root);
        result
    }

    fn apply_transaction(
        &self,
        packages: &[Package],
        state: &mut State,
        staging: &Path,
        backup: &Path,
        progress: &ProgressCallback,
    ) -> Result<Vec<InstalledPackage>, PackageError> {
        let mut new_records = Vec::new();
        let previous_records: BTreeMap<String, InstalledPackage> = packages
            .iter()
            .filter_map(|package| {
                state
                    .packages
                    .get(&package.name)
                    .cloned()
                    .map(|old| (package.name.clone(), old))
            })
            .collect();
        let mut staged_files = BTreeSet::new();
        for package in packages {
            let archive = self.download(package, Arc::clone(progress))?;
            let package_staging = staging.join(&package.name);
            fs::create_dir_all(&package_staging).map_err(|source| io(&package_staging, source))?;
            let files = extract_archive(&archive, &package_staging)?;
            for file in &files {
                if !staged_files.insert(file.clone()) {
                    return Err(PackageError::Conflict(file.clone()));
                }
                let destination = self.config.prefix.join(file);
                if destination.exists() {
                    let owned = state.packages.iter().find(|(name, record)| {
                        record.files.contains(file) && packages.iter().any(|new| new.name == **name)
                    });
                    if owned.is_none() {
                        return Err(PackageError::Conflict(format!(
                            "{} is unmanaged or owned by another package",
                            file
                        )));
                    }
                }
            }
            new_records.push((package, files));
        }
        for (_package, files) in &new_records {
            for file in files {
                let destination = self.config.prefix.join(file);
                if destination.is_file() {
                    let saved = backup.join(file);
                    if let Some(parent) = saved.parent() {
                        fs::create_dir_all(parent).map_err(|source| io(parent, source))?;
                    }
                    fs::copy(&destination, &saved).map_err(|source| io(&destination, source))?;
                }
            }
        }
        for package in packages {
            if let Some(previous) = state.packages.get(&package.name) {
                for file in &previous.files {
                    let destination = self.config.prefix.join(file);
                    if destination.is_file() {
                        let saved = backup.join(file);
                        if let Some(parent) = saved.parent() {
                            fs::create_dir_all(parent).map_err(|source| io(parent, source))?;
                        }
                        fs::copy(&destination, &saved)
                            .map_err(|source| io(&destination, source))?;
                    }
                }
            }
        }
        let mut committed = Vec::new();
        for (package, files) in &new_records {
            progress(Progress::Installing {
                package: package.name.clone(),
            });
            for file in files {
                let source = staging.join(&package.name).join(file);
                let destination = self.config.prefix.join(file);
                if let Some(parent) = destination.parent() {
                    if let Err(error) = fs::create_dir_all(parent) {
                        rollback(&self.config.prefix, backup, &committed);
                        return Err(io(parent, error));
                    }
                }
                if destination.exists() && fs::remove_file(&destination).is_err() {
                    rollback(&self.config.prefix, backup, &committed);
                    return Err(PackageError::Conflict(format!("Cannot replace {file}")));
                }
                match fs::rename(&source, &destination) {
                    Ok(()) => committed.push(file.clone()),
                    Err(error) => {
                        rollback(&self.config.prefix, backup, &committed);
                        return Err(io(&destination, error));
                    }
                }
            }
            let record = InstalledPackage {
                name: package.name.clone(),
                version: package.version.clone(),
                repository: package.repository.clone(),
                dependencies: package.dependencies.clone(),
                files: files.clone(),
            };
            state.packages.insert(package.name.clone(), record.clone());
            progress(Progress::Complete {
                package: package.name.clone(),
            });
        }
        for (package, files) in &new_records {
            if let Some(previous) = previous_records.get(&package.name).cloned() {
                for file in previous.files {
                    if files.contains(&file)
                        || new_records.iter().any(|(_, other)| other.contains(&file))
                    {
                        continue;
                    }
                    let destination = self.config.prefix.join(&file);
                    if destination.is_file() {
                        if let Err(error) = fs::remove_file(&destination) {
                            rollback(&self.config.prefix, backup, &committed);
                            return Err(io(&destination, error));
                        }
                        committed.push(file);
                    }
                }
            }
        }
        if let Err(error) = self.write_state(state) {
            rollback(&self.config.prefix, backup, &committed);
            return Err(error);
        }
        Ok(new_records
            .into_iter()
            .map(|(package, files)| InstalledPackage {
                name: package.name.clone(),
                version: package.version.clone(),
                repository: package.repository.clone(),
                dependencies: package.dependencies.clone(),
                files,
            })
            .collect())
    }

    fn download(
        &self,
        package: &Package,
        progress: ProgressCallback,
    ) -> Result<PathBuf, PackageError> {
        let path = self
            .config
            .cache
            .join(format!("{}-{}.tar", package.name, package.version));
        if path.exists() && verify_checksum(&path, &package.sha256)? {
            return Ok(path);
        }
        let part = path.with_extension("tar.part");
        let mut offset = fs::metadata(&part)
            .map(|metadata| metadata.len())
            .unwrap_or(0);
        if offset == package.size {
            if verify_checksum(&part, &package.sha256)? {
                fs::rename(&part, &path).map_err(|source| io(&path, source))?;
                return Ok(path);
            }
            fs::remove_file(&part).map_err(|source| io(&part, source))?;
            offset = 0;
        } else if offset > package.size {
            fs::remove_file(&part).map_err(|source| io(&part, source))?;
            offset = 0;
        }
        read_url(&package.url, Some((&part, offset, package, progress)))?;
        if verify_checksum(&part, &package.sha256)? {
            fs::rename(&part, &path).map_err(|source| io(&path, source))?;
            Ok(path)
        } else {
            Err(PackageError::Checksum(package.name.clone()))
        }
    }

    pub fn remove(&self, name: &str) -> Result<(), PackageError> {
        let _lock = self.lock()?;
        let mut state = self.read_state()?;
        if !state.packages.contains_key(name) {
            return Err(PackageError::NotInstalled(name.into()));
        }
        let required: Vec<_> = state
            .packages
            .values()
            .filter(|package| package.name != name && package.dependencies.contains_key(name))
            .map(|package| package.name.clone())
            .collect();
        if !required.is_empty() {
            return Err(PackageError::Required(name.into(), required.join(", ")));
        }
        let record = state
            .packages
            .get(name)
            .cloned()
            .ok_or_else(|| PackageError::NotInstalled(name.into()))?;
        let root = self
            .state_dir()
            .join("transactions")
            .join(format!("remove-{}", unique_suffix()));
        for file in &record.files {
            let source = self.config.prefix.join(file);
            if source.is_file() {
                let saved = root.join(file);
                if let Some(parent) = saved.parent() {
                    fs::create_dir_all(parent).map_err(|error| io(parent, error))?;
                }
                fs::copy(&source, &saved).map_err(|error| io(&source, error))?;
            }
        }
        let mut removed = Vec::new();
        for file in record.files.iter().rev() {
            let path = self.config.prefix.join(file);
            if path.is_file() {
                if let Err(error) = fs::remove_file(&path) {
                    rollback(&self.config.prefix, &root, &removed);
                    let _ = fs::remove_dir_all(&root);
                    return Err(io(&path, error));
                }
                removed.push(file.clone());
            }
        }
        state.packages.remove(name);
        if let Err(error) = self.write_state(&state) {
            rollback(&self.config.prefix, &root, &removed);
            let _ = fs::remove_dir_all(&root);
            return Err(error);
        }
        let _ = fs::remove_dir_all(&root);
        Ok(())
    }

    pub fn update(&self) -> Result<Vec<Package>, PackageError> {
        self.search("")
    }

    pub fn upgrade(
        &self,
        progress: ProgressCallback,
    ) -> Result<Vec<InstalledPackage>, PackageError> {
        let available = self.load_indices(&progress)?;
        let _lock = self.lock()?;
        let state = self.read_state()?;
        let mut selected = BTreeMap::new();
        let mut constraints = BTreeMap::new();
        for package in state.packages.values() {
            let requirement = VersionReq::parse(&format!(">={}", package.version))
                .map_err(|error| PackageError::Constraint(error.to_string()))?;
            resolve(
                &package.name,
                requirement,
                &available,
                &mut constraints,
                &mut selected,
            )?;
        }
        let by_key: HashMap<(String, Version), Package> = available
            .into_iter()
            .map(|package| ((package.name.clone(), package.version.clone()), package))
            .collect();
        let packages: Vec<Package> = selected
            .into_iter()
            .filter_map(|key| by_key.get(&key).cloned())
            .collect();
        validate_final_graph(&state, &packages)?;
        self.install_selected(packages, state, progress)
    }
}

fn validate_final_graph(state: &State, selected: &[Package]) -> Result<(), PackageError> {
    let mut graph: BTreeMap<&str, (&Version, &BTreeMap<String, String>)> = state
        .packages
        .iter()
        .map(|(name, package)| (name.as_str(), (&package.version, &package.dependencies)))
        .collect();
    for package in selected {
        validate_name(&package.name)?;
        if let Some(installed) = state.packages.get(&package.name) {
            if package.version < installed.version {
                return Err(PackageError::Dependency(format!(
                    "Refusing to downgrade {} from {} to {}",
                    package.name, installed.version, package.version
                )));
            }
        }
        graph.insert(&package.name, (&package.version, &package.dependencies));
    }
    for (name, (_, dependencies)) in &graph {
        validate_name(name)?;
        for (dependency, requirement) in dependencies.iter() {
            validate_name(dependency).map_err(|_| {
                PackageError::Dependency(format!(
                    "{name} has an invalid dependency name: {dependency}"
                ))
            })?;
            let requirement = VersionReq::parse(requirement).map_err(|error| {
                PackageError::Dependency(format!(
                    "{name} dependency {dependency} has an invalid version constraint {requirement:?}: {error}"
                ))
            })?;
            let Some((dependency_version, _)) = graph.get(dependency.as_str()) else {
                return Err(PackageError::Dependency(format!(
                    "{name} requires {dependency}, but it is missing from the final package graph"
                )));
            };
            if !requirement.matches(dependency_version) {
                return Err(PackageError::Dependency(format!(
                    "{name} requires {dependency} {requirement}, but the final package graph has {dependency_version}"
                )));
            }
        }
    }
    Ok(())
}

fn resolve(
    name: &str,
    requirement: VersionReq,
    packages: &[Package],
    constraints: &mut BTreeMap<String, Vec<VersionReq>>,
    selected: &mut BTreeMap<String, Version>,
) -> Result<(), PackageError> {
    constraints
        .entry(name.into())
        .or_default()
        .push(requirement);
    solve(packages, constraints, selected).map_err(|_| PackageError::NotFound(name.into()))
}

fn solve(
    packages: &[Package],
    constraints: &mut BTreeMap<String, Vec<VersionReq>>,
    selected: &mut BTreeMap<String, Version>,
) -> Result<(), PackageError> {
    if selected.iter().any(|(name, version)| {
        constraints.get(name).is_some_and(|requirements| {
            requirements
                .iter()
                .any(|requirement| !requirement.matches(version))
        })
    }) {
        return Err(PackageError::Dependency(
            "Selected versions violate their constraints".into(),
        ));
    }
    let next_name = constraints
        .keys()
        .filter(|name| !selected.contains_key(*name))
        .min_by_key(|name| {
            packages
                .iter()
                .filter(|package| {
                    package.name == ***name
                        && constraints[*name]
                            .iter()
                            .all(|requirement| requirement.matches(&package.version))
                })
                .count()
        })
        .cloned();
    let Some(name) = next_name else {
        return Ok(());
    };
    let mut candidates: Vec<_> = packages
        .iter()
        .filter(|package| {
            package.name == name
                && constraints[&name]
                    .iter()
                    .all(|requirement| requirement.matches(&package.version))
        })
        .collect();
    candidates.sort_by(|a, b| b.version.cmp(&a.version));
    for candidate in candidates {
        let mut next_constraints = constraints.clone();
        let mut next_selected = selected.clone();
        next_selected.insert(name.clone(), candidate.version.clone());
        let mut valid = true;
        for (dependency, requirement) in &candidate.dependencies {
            let requirement = VersionReq::parse(requirement)
                .map_err(|error| PackageError::Constraint(error.to_string()))?;
            if next_selected
                .get(dependency)
                .is_some_and(|version| !requirement.matches(version))
            {
                valid = false;
                break;
            }
            next_constraints
                .entry(dependency.clone())
                .or_default()
                .push(requirement);
        }
        if valid && solve(packages, &mut next_constraints, &mut next_selected).is_ok() {
            *constraints = next_constraints;
            *selected = next_selected;
            return Ok(());
        }
    }
    Err(PackageError::NotFound(name))
}

fn read_url(
    url: &str,
    destination: Option<(&Path, u64, &Package, ProgressCallback)>,
) -> Result<Vec<u8>, PackageError> {
    if url.starts_with("file://") {
        let source_path = url::Url::parse(url)
            .map_err(|error| PackageError::Network(error.to_string()))?
            .to_file_path()
            .map_err(|_| PackageError::Network(format!("Invalid file repository URL: {url}")))?;
        if let Some((destination, _, package, progress)) = destination {
            let mut source =
                fs::File::open(&source_path).map_err(|error| io(&source_path, error))?;
            let mut file = fs::File::create(destination).map_err(|error| io(destination, error))?;
            let mut downloaded = 0_u64;
            let mut buffer = [0_u8; 64 * 1024];
            loop {
                let count = source
                    .read(&mut buffer)
                    .map_err(|error| io(&source_path, error))?;
                if count == 0 {
                    break;
                }
                file.write_all(&buffer[..count])
                    .map_err(|error| io(destination, error))?;
                downloaded += count as u64;
                progress(Progress::Downloading {
                    package: package.name.clone(),
                    downloaded,
                    total: package.size,
                });
            }
            file.sync_all().map_err(|error| io(destination, error))?;
            return Ok(Vec::new());
        }
        return fs::read(&source_path).map_err(|error| io(&source_path, error));
    }
    let parsed = url::Url::parse(url).map_err(|error| PackageError::Network(error.to_string()))?;
    if parsed.scheme() != "https" && parsed.scheme() != "http" {
        return Err(PackageError::Network(
            "Only file, HTTP and HTTPS repositories are supported".into(),
        ));
    }
    let offset = destination.as_ref().map(|value| value.1).unwrap_or(0);
    let client = reqwest::blocking::Client::builder()
        .connect_timeout(Duration::from_secs(20))
        .timeout(Duration::from_secs(300))
        .build()
        .map_err(|error| PackageError::Network(error.to_string()))?;
    let mut request = client.get(parsed);
    if offset > 0 {
        request = request.header(reqwest::header::RANGE, format!("bytes={offset}-"));
    }
    let response = request
        .send()
        .map_err(|error| PackageError::Network(error.to_string()))?;
    let status = response.status();
    if status == reqwest::StatusCode::RANGE_NOT_SATISFIABLE && offset > 0 {
        if let Some((path, _, package, progress)) = destination {
            fs::remove_file(path).map_err(|source| io(path, source))?;
            return read_url(url, Some((path, 0, package, progress)));
        }
    }
    if !status.is_success() {
        return Err(PackageError::Network(format!("{url}: HTTP {status}")));
    }
    let resumed = offset > 0 && status == reqwest::StatusCode::PARTIAL_CONTENT;
    let mut response = response;
    if let Some((path, _, package, progress)) = destination {
        let mut file = fs::OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(!resumed)
            .append(resumed)
            .open(path)
            .map_err(|source| io(path, source))?;
        let mut buffer = [0_u8; 64 * 1024];
        let mut downloaded = if resumed { offset } else { 0 };
        loop {
            let count = response
                .read(&mut buffer)
                .map_err(|error| PackageError::Network(error.to_string()))?;
            if count == 0 {
                break;
            }
            file.write_all(&buffer[..count])
                .map_err(|source| io(path, source))?;
            downloaded += count as u64;
            progress(Progress::Downloading {
                package: package.name.clone(),
                downloaded,
                total: package.size,
            });
        }
        file.sync_all().map_err(|source| io(path, source))?;
        Ok(Vec::new())
    } else {
        response
            .bytes()
            .map(|bytes| bytes.to_vec())
            .map_err(|error| PackageError::Network(error.to_string()))
    }
}

fn extract_archive(archive: &Path, destination: &Path) -> Result<Vec<String>, PackageError> {
    let file = fs::File::open(archive).map_err(|source| io(archive, source))?;
    let mut archive = tar::Archive::new(file);
    let mut files = Vec::new();
    for entry in archive
        .entries()
        .map_err(|source| io(Path::new("<archive>"), source))?
    {
        let mut entry = entry.map_err(|source| io(Path::new("<archive>"), source))?;
        let path = entry
            .path()
            .map_err(|source| io(Path::new("<archive>"), source))?
            .into_owned();
        let safe = safe_relative(&path)?;
        let entry_type = entry.header().entry_type();
        if entry_type.is_dir() {
            continue;
        }
        if !entry_type.is_file() {
            return Err(PackageError::UnsafePath(format!(
                "{} ({entry_type:?})",
                path.display()
            )));
        }
        let target = destination.join(&safe);
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).map_err(|source| io(parent, source))?;
        }
        entry
            .unpack(&target)
            .map_err(|source| io(&target, source))?;
        files.push(safe.to_string_lossy().replace('\\', "/"));
    }
    files.sort();
    Ok(files)
}

fn safe_relative(path: &Path) -> Result<PathBuf, PackageError> {
    if path.as_os_str().is_empty() || path.is_absolute() {
        return Err(PackageError::UnsafePath(path.display().to_string()));
    }
    let mut output = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Normal(value) => output.push(value),
            Component::CurDir => {}
            _ => return Err(PackageError::UnsafePath(path.display().to_string())),
        }
    }
    if output.starts_with(".dango") {
        return Err(PackageError::UnsafePath(path.display().to_string()));
    }
    Ok(output)
}

fn verify_checksum(path: &Path, expected: &str) -> Result<bool, PackageError> {
    let mut file = fs::File::open(path).map_err(|source| io(path, source))?;
    let mut hash = Sha256::new();
    let mut buffer = [0_u8; 64 * 1024];
    loop {
        let count = file.read(&mut buffer).map_err(|source| io(path, source))?;
        if count == 0 {
            break;
        }
        hash.update(&buffer[..count]);
    }
    Ok(hex::encode(hash.finalize()).eq_ignore_ascii_case(expected))
}

fn validate_name(name: &str) -> Result<(), PackageError> {
    if name.is_empty()
        || !name
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'+'))
    {
        return Err(PackageError::State(format!("Invalid package name: {name}")));
    }
    Ok(())
}

fn rollback(prefix: &Path, backup: &Path, committed: &[String]) {
    for file in committed.iter().rev() {
        let destination = prefix.join(file);
        let saved = backup.join(file);
        if saved.exists() {
            let _ = fs::copy(saved, &destination);
        } else {
            let _ = fs::remove_file(destination);
        }
    }
}

fn unique_suffix() -> u128 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_nanos())
        .unwrap_or(0)
}

fn io(path: &Path, source: std::io::Error) -> PackageError {
    PackageError::Io {
        path: path.to_path_buf(),
        source,
    }
}

pub fn no_progress() -> ProgressCallback {
    Arc::new(|_| {})
}

#[cfg(test)]
mod tests {
    use super::*;

    fn package(name: &str, version: &str, dependencies: &[(&str, &str)]) -> Package {
        Package {
            name: name.into(),
            version: Version::parse(version).expect("version"),
            description: String::new(),
            dependencies: dependencies
                .iter()
                .map(|(name, req)| ((*name).into(), (*req).into()))
                .collect(),
            url: String::new(),
            sha256: "00".repeat(32),
            size: 0,
            repository: "test".into(),
        }
    }

    #[test]
    fn rejects_archive_traversal() {
        assert!(safe_relative(Path::new("../../system/bin")).is_err());
        assert!(safe_relative(Path::new("/absolute")).is_err());
        assert!(safe_relative(Path::new(".dango/installed.json")).is_err());
        assert_eq!(
            safe_relative(Path::new("./bin/tool")).expect("safe"),
            PathBuf::from("bin/tool")
        );
    }

    #[test]
    fn resolves_dependencies_with_backtracking() {
        let packages = vec![
            package("app", "1.0.0", &[("a", "^1"), ("b", "^1")]),
            package("a", "1.1.0", &[("b", "=2.0.0")]),
            package("a", "1.0.0", &[("b", "^1")]),
            package("b", "2.0.0", &[]),
            package("b", "1.0.0", &[]),
        ];
        let mut constraints = BTreeMap::new();
        let mut selected = BTreeMap::new();
        resolve(
            "app",
            VersionReq::STAR,
            &packages,
            &mut constraints,
            &mut selected,
        )
        .expect("resolve");
        assert_eq!(selected["a"], Version::new(1, 0, 0));
        assert_eq!(selected["b"], Version::new(1, 0, 0));
    }

    #[test]
    fn package_repository_roundtrips_and_empty_repository_is_omitted() {
        let mut package = package("tool", "1.2.3", &[]);
        let value = serde_json::to_value(&package).expect("serialize");
        assert_eq!(value["repository"], "test");
        let decoded: Package = serde_json::from_value(value).expect("deserialize");
        assert_eq!(decoded.repository, "test");

        package.repository.clear();
        let value = serde_json::to_value(&package).expect("serialize empty");
        assert!(value.get("repository").is_none());
        let decoded: Package = serde_json::from_value(value).expect("deserialize index");
        assert!(decoded.repository.is_empty());
    }

    #[test]
    fn final_graph_rejects_missing_incompatible_and_downgraded_dependencies() {
        let selected = vec![package("app", "1.0.0", &[("lib", "^2")])];
        let error = validate_final_graph(&State::default(), &selected).expect_err("missing");
        assert!(error
            .to_string()
            .contains("missing from the final package graph"));

        let mut state = State::default();
        state.packages.insert(
            "lib".into(),
            InstalledPackage {
                name: "lib".into(),
                version: Version::new(1, 0, 0),
                repository: "test".into(),
                dependencies: BTreeMap::new(),
                files: Vec::new(),
            },
        );
        let error = validate_final_graph(&state, &selected).expect_err("incompatible");
        assert!(error.to_string().contains("requires lib ^2"));

        state.packages.insert(
            "app".into(),
            InstalledPackage {
                name: "app".into(),
                version: Version::new(2, 0, 0),
                repository: "test".into(),
                dependencies: BTreeMap::new(),
                files: Vec::new(),
            },
        );
        let error = validate_final_graph(&state, &selected).expect_err("downgrade");
        assert!(error.to_string().contains("Refusing to downgrade app"));
    }

    struct TestRepository {
        root: PathBuf,
        repository: PathBuf,
        prefix: PathBuf,
        public_key: String,
        packages: Vec<Package>,
    }

    impl TestRepository {
        fn new(label: &str) -> Self {
            let root =
                std::env::temp_dir().join(format!("dango-package-{label}-{}", unique_suffix()));
            let repository = root.join("repository");
            let prefix = root.join("prefix");
            fs::create_dir_all(&repository).expect("repository");
            Self {
                root,
                repository,
                prefix,
                public_key: String::new(),
                packages: Vec::new(),
            }
        }

        fn add(&mut self, name: &str, dependencies: BTreeMap<String, String>, content: &str) {
            self.add_version(name, "1.0.0", dependencies, content);
        }

        fn add_version(
            &mut self,
            name: &str,
            version: &str,
            dependencies: BTreeMap<String, String>,
            content: &str,
        ) {
            let relative = format!("{name}-{version}.tar");
            let archive_path = self.repository.join(&relative);
            let file = fs::File::create(&archive_path).expect("archive");
            let mut archive = tar::Builder::new(file);
            let mut header = tar::Header::new_gnu();
            header.set_path(format!("bin/{name}")).expect("path");
            header.set_size(content.len() as u64);
            header.set_mode(0o755);
            header.set_mtime(0);
            header.set_cksum();
            archive.append(&header, content.as_bytes()).expect("append");
            archive
                .into_inner()
                .expect("finish")
                .sync_all()
                .expect("sync");
            let bytes = fs::read(&archive_path).expect("read archive");
            self.packages.push(Package {
                name: name.into(),
                version: Version::parse(version).expect("version"),
                description: "Integration test".into(),
                dependencies,
                url: relative,
                sha256: hex::encode(Sha256::digest(&bytes)),
                size: bytes.len() as u64,
                repository: "test".into(),
            });
        }

        fn sign(&mut self) {
            use ed25519_dalek::Signer;
            let secret: [u8; 32] = core::array::from_fn(|index| index as u8);
            let key = ed25519_dalek::SigningKey::from_bytes(&secret);
            self.public_key = BASE64.encode(key.verifying_key().to_bytes());
            let index = serde_json::to_vec_pretty(&Index {
                format: 1,
                repository: "test".into(),
                packages: self.packages.clone(),
            })
            .expect("index");
            fs::write(self.repository.join("index.json"), &index).expect("write index");
            fs::write(
                self.repository.join("index.json.sig"),
                key.sign(&index).to_bytes(),
            )
            .expect("signature");
        }

        fn manager(&self) -> PackageManager {
            PackageManager::new(PackageConfig {
                prefix: self.prefix.clone(),
                cache: self.root.join("cache"),
                repositories: vec![Repository {
                    name: "test".into(),
                    url: url::Url::from_directory_path(&self.repository)
                        .expect("URL")
                        .to_string(),
                    public_key: self.public_key.clone(),
                }],
            })
            .expect("manager")
        }
    }

    impl Drop for TestRepository {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.root);
        }
    }

    #[test]
    fn signed_dependency_install_and_ordered_removal_work() {
        let mut repository = TestRepository::new("install");
        repository.add("greeter", BTreeMap::new(), "hello");
        repository.add(
            "app",
            BTreeMap::from([("greeter".into(), "^1".into())]),
            "app",
        );
        repository.sign();
        let manager = repository.manager();
        let installed = manager
            .install("app", None, no_progress())
            .expect("install");
        assert_eq!(installed.len(), 2);
        assert_eq!(
            fs::read_to_string(repository.prefix.join("bin/greeter")).expect("payload"),
            "hello"
        );
        assert!(matches!(
            manager.remove("greeter"),
            Err(PackageError::Required(_, _))
        ));
        manager.remove("app").expect("remove app");
        manager.remove("greeter").expect("remove dependency");
        assert!(manager.list().expect("list").is_empty());
    }

    #[test]
    fn signed_indices_reject_invalid_dependency_names_and_constraints() {
        let mut repository = TestRepository::new("invalid-dependency-name");
        repository.add(
            "app",
            BTreeMap::from([("../lib".into(), "^1".into())]),
            "app",
        );
        repository.sign();
        let error = repository
            .manager()
            .install("app", None, no_progress())
            .expect_err("invalid dependency name");
        assert!(error
            .to_string()
            .contains("invalid dependency name: ../lib"));

        let mut repository = TestRepository::new("invalid-dependency-constraint");
        repository.add(
            "app",
            BTreeMap::from([("lib".into(), "not a requirement".into())]),
            "app",
        );
        repository.sign();
        let error = repository
            .manager()
            .install("app", None, no_progress())
            .expect_err("invalid dependency constraint");
        assert!(error
            .to_string()
            .contains("lib has an invalid version constraint"));
    }

    #[test]
    fn signature_and_checksum_failures_do_not_install_files() {
        let mut repository = TestRepository::new("verify");
        repository.add("tool", BTreeMap::new(), "payload");
        repository.sign();
        let manager = repository.manager();
        let index = repository.repository.join("index.json");
        let original = fs::read(&index).expect("index");
        fs::write(&index, b"{}").expect("tamper");
        assert!(matches!(
            manager.install("tool", None, no_progress()),
            Err(PackageError::InvalidSignature(_))
        ));
        fs::write(&index, original).expect("restore index");
        let archive = repository.repository.join("tool-1.0.0.tar");
        fs::write(&archive, b"not the signed archive").expect("tamper archive");
        assert!(matches!(
            manager.install("tool", None, no_progress()),
            Err(PackageError::Checksum(_))
        ));
        assert!(!repository.prefix.join("bin/tool").exists());
        assert!(manager.list().expect("state").is_empty());
    }

    #[test]
    fn complete_valid_part_is_promoted_without_downloading() {
        let mut repository = TestRepository::new("complete-part");
        repository.add("tool", BTreeMap::new(), "complete payload");
        repository.sign();
        let manager = repository.manager();
        let archive = fs::read(repository.repository.join("tool-1.0.0.tar")).expect("archive");
        let part = repository.root.join("cache/tool-1.0.0.tar.part");
        fs::write(&part, archive).expect("complete part");
        manager
            .install("tool", None, no_progress())
            .expect("install complete part");
        assert!(!part.exists());
        assert!(repository.root.join("cache/tool-1.0.0.tar").exists());
        assert_eq!(
            fs::read_to_string(repository.prefix.join("bin/tool")).expect("payload"),
            "complete payload"
        );
    }

    #[test]
    fn complete_corrupt_part_is_discarded_and_restarted() {
        let mut repository = TestRepository::new("corrupt-part");
        repository.add("tool", BTreeMap::new(), "replacement payload");
        let listener = std::net::TcpListener::bind("127.0.0.1:0").expect("bind server");
        let address = listener.local_addr().expect("server address");
        let archive_path = repository.repository.join("tool-1.0.0.tar");
        let archive = fs::read(&archive_path).expect("archive bytes");
        repository.packages[0].url = format!("http://{address}/tool.tar");
        repository.sign();
        let response_archive = archive.clone();
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().expect("accept");
            let mut request = [0_u8; 4096];
            let count = stream.read(&mut request).expect("read request");
            let request = String::from_utf8_lossy(&request[..count]);
            assert!(!request.to_ascii_lowercase().contains("range:"));
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                response_archive.len()
            )
            .expect("headers");
            stream.write_all(&response_archive).expect("body");
        });
        let manager = repository.manager();
        let part = repository.root.join("cache/tool-1.0.0.tar.part");
        let mut corrupt = archive;
        corrupt[0] ^= 0xff;
        fs::write(&part, corrupt).expect("corrupt complete part");
        manager
            .install("tool", None, no_progress())
            .expect("restart corrupt part");
        server.join().expect("server thread");
        assert_eq!(
            fs::read_to_string(repository.prefix.join("bin/tool")).expect("payload"),
            "replacement payload"
        );
    }

    #[test]
    fn resumes_http_downloads_only_from_a_partial_content_response() {
        let mut repository = TestRepository::new("resume");
        repository.add(
            "tool",
            BTreeMap::new(),
            "a payload larger than the resume offset",
        );
        let listener = std::net::TcpListener::bind("127.0.0.1:0").expect("bind server");
        let address = listener.local_addr().expect("server address");
        let archive_path = repository.repository.join("tool-1.0.0.tar");
        let archive = fs::read(&archive_path).expect("archive bytes");
        let offset = 128_usize;
        repository.packages[0].url = format!("http://{address}/tool.tar");
        repository.sign();
        let response_archive = archive.clone();
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().expect("accept");
            let mut request = [0_u8; 4096];
            let count = stream.read(&mut request).expect("read request");
            let request = String::from_utf8_lossy(&request[..count]);
            assert!(request.contains("Range: bytes=128-") || request.contains("range: bytes=128-"));
            let body = &response_archive[offset..];
            write!(stream, "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 128-{}/{}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", response_archive.len() - 1, response_archive.len(), body.len()).expect("headers");
            stream.write_all(body).expect("body");
        });
        let manager = repository.manager();
        let part = repository.root.join("cache/tool-1.0.0.tar.part");
        fs::write(&part, &archive[..offset]).expect("partial download");
        manager
            .install("tool", None, no_progress())
            .expect("resumed install");
        server.join().expect("server thread");
        assert_eq!(
            fs::read_to_string(repository.prefix.join("bin/tool")).expect("installed"),
            "a payload larger than the resume offset"
        );
    }
}
