use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use std::fs::{self, File};
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Architecture { Aarch64, X86_64, Arm32, Unknown }

#[derive(Debug, Clone)]
pub struct RuntimeConfig {
    pub rootfs: PathBuf,
    pub executable: PathBuf,
    pub allow_network: bool,
    pub memory_limit_bytes: u64,
}

#[derive(Debug, thiserror::Error)]
pub enum SandboxError {
    #[error("root filesystem directory does not exist")]
    MissingRootfs,
    #[error("executable path must be absolute")]
    ExecutableMustBeAbsolute,
    #[error("memory limit must be non-zero")]
    InvalidMemoryLimit,
}

pub fn validate_config(config: &RuntimeConfig) -> Result<(), SandboxError> {
    if !config.rootfs.is_dir() { return Err(SandboxError::MissingRootfs); }
    if !config.executable.is_absolute() { return Err(SandboxError::ExecutableMustBeAbsolute); }
    if config.memory_limit_bytes == 0 { return Err(SandboxError::InvalidMemoryLimit); }
    Ok(())
}

pub fn detect_elf_architecture(path: &Path) -> std::io::Result<Architecture> {
    use std::io::Read;
    let mut file = File::open(path)?;
    let mut header = [0u8; 20];
    file.read_exact(&mut header)?;
    if &header[0..4] != b"\x7FELF" { return Ok(Architecture::Unknown); }
    let machine = u16::from_le_bytes([header[18], header[19]]);
    Ok(match machine {
        183 => Architecture::Aarch64,
        62 => Architecture::X86_64,
        40 => Architecture::Arm32,
        _ => Architecture::Unknown,
    })
}

static CHILD: Mutex<Option<Child>> = Mutex::new(None);

fn java_string(env: &mut JNIEnv, value: JString) -> Result<String, String> {
    env.get_string(&value)
        .map(|s| s.into())
        .map_err(|e| format!("Invalid Java string: {e}"))
}

fn to_java_string(env: &mut JNIEnv, message: String) -> jstring {
    env.new_string(message).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

fn safe_archive_path(path: &Path) -> bool {
    !path.as_os_str().is_empty()
        && path.components().all(|component| matches!(
            component,
            std::path::Component::Normal(_) | std::path::Component::CurDir
        ))
}

/// Import a gzip-compressed tar archive into app-private storage.
/// tar::Archive::unpack_in rejects entries escaping the destination directory.
fn import_rootfs_archive(archive_path: &Path, destination: &Path) -> Result<(), String> {
    const MAX_ENTRIES: usize = 200_000;
    const MAX_UNPACKED_BYTES: u64 = 2 * 1024 * 1024 * 1024;

    if !archive_path.is_file() {
        return Err("Rootfs archive file does not exist.".into());
    }
    if destination.exists() && !destination.is_dir() {
        return Err("Rootfs destination exists and is not a directory.".into());
    }

    let staging = destination.with_extension("rootfs-staging");
    let backup = destination.with_extension("rootfs-backup");
    if staging.exists() { fs::remove_dir_all(&staging).map_err(|e| e.to_string())?; }
    if backup.exists() { fs::remove_dir_all(&backup).map_err(|e| e.to_string())?; }
    fs::create_dir_all(&staging).map_err(|e| format!("Could not create staging directory: {e}"))?;

    let result = (|| -> Result<(), String> {
        let input = File::open(archive_path).map_err(|e| format!("Could not open archive: {e}"))?;
        let decoder = flate2::read::GzDecoder::new(input);
        let mut archive = tar::Archive::new(decoder);

        let entries = archive.entries().map_err(|e| format!("Invalid tar archive: {e}"))?;
        let mut count = 0usize;
        let mut total = 0u64;
        for item in entries {
            let entry = item.map_err(|e| format!("Invalid tar entry: {e}"))?;
            count += 1;
            if count > MAX_ENTRIES {
                return Err("Rootfs archive contains too many entries.".into());
            }
            let path = entry.path().map_err(|e| format!("Invalid archive path: {e}"))?;
            if !safe_archive_path(&path) {
                return Err(format!("Unsafe rootfs archive path: {}", path.display()));
            }
            let kind = entry.header().entry_type();
            if !(kind.is_file() || kind.is_dir() || kind.is_symlink() || kind.is_hard_link()) {
                return Err(format!("Unsupported special file in rootfs archive: {}", path.display()));
            }
            if kind.is_hard_link() {
                if let Some(target) = entry.link_name().map_err(|e| format!("Invalid hard link: {e}"))? {
                    if !safe_archive_path(&target) {
                        return Err(format!("Unsafe hard-link target: {}", target.display()));
                    }
                }
            }
            total = total.saturating_add(entry.size());
            if total > MAX_UNPACKED_BYTES {
                return Err("Rootfs archive exceeds the 2 GiB expanded-size limit.".into());
            }
        }

        let input = File::open(archive_path).map_err(|e| format!("Could not reopen archive: {e}"))?;
        let decoder = flate2::read::GzDecoder::new(input);
        let mut archive = tar::Archive::new(decoder);
        archive.unpack_in(&staging).map_err(|e| format!("Rootfs extraction failed: {e}"))?;

        let root = if staging.join("bin/sh").exists() {
            staging.clone()
        } else {
            let mut candidate = None;
            for entry in fs::read_dir(&staging).map_err(|e| e.to_string())? {
                let path = entry.map_err(|e| e.to_string())?.path();
                if path.is_dir() && path.join("bin/sh").exists() {
                    if candidate.is_some() {
                        return Err("Archive contains multiple possible rootfs directories.".into());
                    }
                    candidate = Some(path);
                }
            }
            candidate.ok_or_else(|| "Archive extracted, but /bin/sh was not found.".to_string())?
        };

        if !root.join("etc").is_dir() || !root.join("usr").is_dir() {
            return Err("Rootfs is incomplete. Expected /etc and /usr.".into());
        }

        if root != staging {
            let normalized = destination.with_extension("rootfs-normalized");
            if normalized.exists() { fs::remove_dir_all(&normalized).map_err(|e| e.to_string())?; }
            fs::rename(&root, &normalized).map_err(|e| e.to_string())?;
            fs::remove_dir_all(&staging).map_err(|e| e.to_string())?;
            fs::rename(&normalized, &staging).map_err(|e| e.to_string())?;
        }
        Ok(())
    })();

    if let Err(error) = result {
        let _ = fs::remove_dir_all(&staging);
        return Err(error);
    }

    if destination.exists() {
        fs::rename(destination, &backup).map_err(|e| format!("Could not preserve previous rootfs: {e}"))?;
    }
    if let Err(error) = fs::rename(&staging, destination) {
        if backup.exists() { let _ = fs::rename(&backup, destination); }
        let _ = fs::remove_dir_all(&staging);
        return Err(format!("Could not activate imported rootfs: {error}"));
    }
    if backup.exists() { let _ = fs::remove_dir_all(&backup); }
    Ok(())
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_init(
    mut env: JNIEnv, _class: JClass
) -> jstring {
    to_java_string(&mut env, "Linux Sandbox native runtime loaded (ARM64).".to_string())
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_importRootfs(
    mut env: JNIEnv, _class: JClass, archive_j: JString, destination_j: JString
) -> jstring {
    let result = (|| -> Result<String, String> {
        let archive = java_string(&mut env, archive_j)?;
        let destination = java_string(&mut env, destination_j)?;
        import_rootfs_archive(Path::new(&archive), Path::new(&destination))?;
        Ok("Debian rootfs imported successfully.".into())
    })();
    to_java_string(&mut env, result.unwrap_or_else(|e| format!("Import failed: {e}")))
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_checkRootfs(
    mut env: JNIEnv, _class: JClass, rootfs_j: JString
) -> jstring {
    let result = (|| -> Result<String, String> {
        let rootfs = java_string(&mut env, rootfs_j)?;
        let path = Path::new(&rootfs);
        if !path.join("bin/sh").exists() {
            return Err("Debian rootfs is missing /bin/sh.".into());
        }
        if !path.join("etc/os-release").exists() {
            return Err("Missing /etc/os-release. This does not look like a complete Debian rootfs.".into());
        }
        let release = fs::read_to_string(path.join("etc/os-release")).unwrap_or_default();
        let distro = release.lines()
            .find(|line| line.starts_with("PRETTY_NAME="))
            .unwrap_or("Linux userspace detected");
        Ok(format!("Rootfs ready: {distro}"))
    })();
    to_java_string(&mut env, result.unwrap_or_else(|e| format!("Rootfs check failed: {e}")))
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_start(
    mut env: JNIEnv, _class: JClass,
    _proot_j: JString, _rootfs_j: JString, _executable_j: JString
) -> jstring {
    to_java_string(&mut env,
        "Launch blocked: PRoot execution needs the isolated Android runtime service. No imported Linux app was started.".to_string())
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_testUname(
    mut env: JNIEnv, _class: JClass, _proot_j: JString, _rootfs_j: JString
) -> jstring {
    to_java_string(&mut env,
        "Runtime test blocked: PRoot execution is not enabled before isolated-service integration.".to_string())
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_stop(
    mut env: JNIEnv, _class: JClass
) -> jstring {
    to_java_string(&mut env, "No Linux process was started. Runtime execution remains disabled.".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_zero_memory_limit() {
        let cfg = RuntimeConfig {
            rootfs: PathBuf::from("/"),
            executable: PathBuf::from("/bin/sh"),
            allow_network: false,
            memory_limit_bytes: 0,
        };
        assert!(matches!(validate_config(&cfg), Err(SandboxError::InvalidMemoryLimit)));
    }

    #[test]
    fn accepts_normal_rootfs_archive_paths() {
        assert!(safe_archive_path(Path::new("./usr/bin")));
        assert!(safe_archive_path(Path::new("etc/os-release")));
    }

    #[test]
    fn rejects_absolute_and_parent_archive_paths() {
        assert!(!safe_archive_path(Path::new("/etc/passwd")));
        assert!(!safe_archive_path(Path::new("../outside")));
        assert!(!safe_archive_path(Path::new("usr/../../outside")));
    }

    #[test]
    fn rejects_relative_executable() {
        let cfg = RuntimeConfig {
            rootfs: PathBuf::from("/"),
            executable: PathBuf::from("bin/sh"),
            allow_network: false,
            memory_limit_bytes: 1024,
        };
        assert!(matches!(validate_config(&cfg), Err(SandboxError::ExecutableMustBeAbsolute)));
    }
}
