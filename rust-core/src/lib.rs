use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use std::fs::{self, File};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;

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

/// Import a gzip-compressed tar archive into app-private storage.
/// tar::Archive::unpack_in rejects entries escaping the destination directory.
fn import_rootfs_archive(archive_path: &Path, destination: &Path) -> Result<(), String> {
    if !archive_path.is_file() {
        return Err("Rootfs archive file does not exist.".into());
    }
    if destination.exists() {
        fs::remove_dir_all(destination)
            .map_err(|e| format!("Could not clear old rootfs: {e}"))?;
    }
    fs::create_dir_all(destination)
        .map_err(|e| format!("Could not create rootfs directory: {e}"))?;

    let input = File::open(archive_path)
        .map_err(|e| format!("Could not open archive: {e}"))?;
    let decoder = flate2::read::GzDecoder::new(input);
    let mut archive = tar::Archive::new(decoder);
    archive.unpack_in(destination)
        .map_err(|e| format!("Rootfs extraction failed: {e}"))?;

    // Accept either root-level paths or a single wrapper directory.
    let root = if destination.join("bin/sh").exists() {
        destination.to_path_buf()
    } else {
        let mut candidate = None;
        for entry in fs::read_dir(destination).map_err(|e| e.to_string())? {
            let path = entry.map_err(|e| e.to_string())?.path();
            if path.is_dir() && path.join("bin/sh").exists() {
                candidate = Some(path);
                break;
            }
        }
        if let Some(wrapper) = candidate {
            let staging = destination.with_extension("rootfs-staging");
            if staging.exists() { fs::remove_dir_all(&staging).map_err(|e| e.to_string())?; }
            fs::rename(&wrapper, &staging).map_err(|e| e.to_string())?;
            fs::remove_dir_all(destination).map_err(|e| e.to_string())?;
            fs::rename(&staging, destination).map_err(|e| e.to_string())?;
            destination.to_path_buf()
        } else {
            return Err("Archive extracted, but /bin/sh was not found. Check the Debian rootfs archive.".into());
        }
    };

    if !root.join("etc").is_dir() || !root.join("usr").is_dir() {
        return Err("Rootfs is incomplete. Expected /etc and /usr.".into());
    }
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
    proot_j: JString, rootfs_j: JString, executable_j: JString
) -> jstring {
    let result = (|| -> Result<String, String> {
        let proot = java_string(&mut env, proot_j)?;
        let rootfs = java_string(&mut env, rootfs_j)?;
        let executable = java_string(&mut env, executable_j)?;

        if !Path::new(&proot).is_file() { return Err("PRoot binary is missing.".into()); }
        if !Path::new(&rootfs).join("bin/sh").exists() { return Err("Debian rootfs is not ready.".into()); }
        if !executable.starts_with('/') { return Err("Executable path must be absolute.".into()); }

        let mut guard = CHILD.lock().map_err(|_| "Process lock poisoned".to_string())?;
        if let Some(child) = guard.as_mut() {
            match child.try_wait() {
                Ok(None) => return Err("An application is already running.".into()),
                _ => { *guard = None; }
            }
        }

        // PRoot provides userspace compatibility, not a hostile-code security boundary.
        let child = Command::new(&proot)
            .arg("-0").arg("-r").arg(&rootfs)
            .arg("-w").arg("/root")
            .arg("-b").arg("/dev")
            .arg("-b").arg("/proc")
            .arg(executable)
            .env("HOME", "/root")
            .env("TMPDIR", "/tmp")
            .env("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            .env("TERM", "xterm-256color")
            .env("PROOT_LOADER", Path::new(&proot).with_file_name("libproot-loader.so"))
            .env("PROOT_LOADER_32", Path::new(&proot).with_file_name("libproot-loader32.so"))
            .env("PROOT_TMP_DIR", std::env::temp_dir())
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| format!("Could not start PRoot: {e}"))?;

        *guard = Some(child);
        Ok("Started Linux application process.".into())
    })();
    to_java_string(&mut env, result.unwrap_or_else(|e| format!("Launch failed: {e}")))
}


#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_testUname(
    mut env: JNIEnv, _class: JClass, proot_j: JString, rootfs_j: JString
) -> jstring {
    let result = (|| -> Result<String, String> {
        let proot = java_string(&mut env, proot_j)?;
        let rootfs = java_string(&mut env, rootfs_j)?;
        if !Path::new(&proot).is_file() {
            return Err("PRoot binary is missing.".into());
        }
        if !Path::new(&rootfs).join("bin/sh").exists() {
            return Err("Debian rootfs is not ready.".into());
        }

        let output = Command::new(&proot)
            .arg("-0").arg("-r").arg(&rootfs)
            .arg("-b").arg("/dev")
            .arg("-b").arg("/proc")
            .arg("/usr/bin/uname").arg("-m")
            .env("HOME", "/root")
            .env("PATH", "/usr/bin:/bin")
            .env("TERM", "xterm-256color")
            .env("PROOT_LOADER", Path::new(&proot).with_file_name("libproot-loader.so"))
            .env("PROOT_LOADER_32", Path::new(&proot).with_file_name("libproot-loader32.so"))
            .env("PROOT_TMP_DIR", std::env::temp_dir())
            .output()
            .map_err(|e| format!("Could not execute PRoot: {e}"))?;

        let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
        let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
        if !output.status.success() {
            return Err(format!("uname test failed ({}): {}", output.status, stderr));
        }
        if stdout != "aarch64" {
            return Err(format!("Unexpected Debian architecture: {stdout}. Expected aarch64."));
        }
        Ok(format!("PASS: Debian executed /usr/bin/uname -m and reported {stdout}."))
    })();
    to_java_string(&mut env, result.unwrap_or_else(|e| format!("TEST FAILED: {e}")))
}

#[no_mangle]
pub extern "system" fn Java_dev_sandbox_linux_LinuxBridge_stop(
    mut env: JNIEnv, _class: JClass
) -> jstring {
    let result = match CHILD.lock() {
        Ok(mut guard) => match guard.as_mut() {
            Some(child) => {
                let _ = child.kill();
                let _ = child.wait();
                *guard = None;
                "Application stopped.".to_string()
            }
            None => "No tracked application process.".to_string(),
        },
        Err(_) => "Process lock poisoned.".to_string(),
    };
    to_java_string(&mut env, result)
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
