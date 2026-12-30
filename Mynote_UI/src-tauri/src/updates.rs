//! Windows x64 updates. The renderer can approve a version, never a URL, file or key.
use crate::{json, Result, Value};
use base64::{engine::general_purpose::STANDARD, Engine};
use reqwest::{blocking::Client, redirect::Policy};
use semver::Version;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{Read, Write},
    path::Path,
    ptr::{null, null_mut},
    sync::Mutex,
    time::Duration,
};
use windows_sys::Win32::Security::Cryptography::*;

const ORIGIN: &str = "https://47.121.202.205/windows";
const CURRENT: &str = env!("CARGO_PKG_VERSION");
const MAX: u64 = 96 << 20;
const INVALID: &str = "更新信息验证失败，已停止更新";
const OFFLINE: &str = "无法连接更新服务，请检查网络后重试";
static INSTALL: Mutex<()> = Mutex::new(());

#[derive(Deserialize)]
struct Envelope {
    payload: String,
    signature: String,
}

#[derive(Deserialize)]
struct Release {
    product: String,
    version: String,
    size: u64,
    sha256: String,
    notes: String,
}

fn verify(data: &[u8]) -> Result<Release> {
    let message: Envelope = serde_json::from_slice(data)?;
    let payload = STANDARD.decode(message.payload)?;
    let signature = STANDARD.decode(message.signature)?;
    let public = STANDARD.decode(include_str!("../update-key.txt").trim())?;
    let digest = Sha256::digest(&payload);
    if signature.len() != 64 {
        return Err(INVALID.into());
    }
    // Windows CNG verifies the P-256 signature over the exact bytes signed by the publisher.
    unsafe {
        let mut key = null_mut();
        if BCryptImportKeyPair(
            BCRYPT_ECDSA_P256_ALG_HANDLE,
            null_mut(),
            BCRYPT_ECCPUBLIC_BLOB,
            &mut key,
            public.as_ptr(),
            public.len() as u32,
            0,
        ) != 0
        {
            return Err(INVALID.into());
        }
        let status =
            BCryptVerifySignature(key, null(), digest.as_ptr(), 32, signature.as_ptr(), 64, 0);
        BCryptDestroyKey(key);
        if status != 0 {
            return Err(INVALID.into());
        }
    }
    let release: Release = serde_json::from_slice(&payload)?;
    if release.product != "xiaowo-windows-x64"
        || !(1..=MAX).contains(&release.size)
        || release.sha256.len() != 64
        || release.notes.len() > 4096
    {
        return Err(INVALID.into());
    }
    Version::parse(&release.version)?;
    Ok(release)
}

fn newer(version: &str, current: &str) -> Result<bool> {
    Ok(Version::parse(version)?
        .cmp_precedence(&Version::parse(current)?)
        .is_gt())
}

fn client() -> Result<Client> {
    Ok(Client::builder()
        .https_only(true)
        .redirect(Policy::none())
        .no_proxy()
        .connect_timeout(Duration::from_secs(8))
        .timeout(Duration::from_secs(240))
        .build()
        .map_err(|_| OFFLINE)?)
}

fn latest(client: &Client) -> Result<Option<Release>> {
    let response = client
        .get(format!("{ORIGIN}/latest.json"))
        .header("Cache-Control", "no-cache")
        .timeout(Duration::from_secs(12))
        .send()
        .map_err(|_| OFFLINE)?;
    if response.status() != 200 {
        return Err(OFFLINE.into());
    }
    let bytes = crate::https::bytes(response, 16384)?;
    let release = verify(&bytes).map_err(|_| INVALID)?;
    Ok(newer(&release.version, CURRENT)?.then_some(release))
}

#[tauri::command]
pub async fn check_update() -> std::result::Result<Value, String> {
    tauri::async_runtime::spawn_blocking(|| {
        let check = client()
            .and_then(|c| latest(&c))
            .map_err(|e| e.to_string())?;
        Ok(json!({"current":CURRENT,"available":check.map(|r|json!({
            "version":r.version,"size":r.size,"notes":r.notes
        }))}))
    })
    .await
    .map_err(|_| "检查更新失败".to_string())?
}

fn hex(digest: &[u8]) -> String {
    digest.iter().map(|b| format!("{b:02x}")).collect()
}

fn stage(
    mut input: impl Read,
    release: &Release,
    dir: &Path,
    mut progress: impl FnMut(u64),
) -> Result<tempfile::TempPath> {
    let mut file = tempfile::Builder::new()
        .prefix(".xiaowo-")
        .suffix(".part")
        .tempfile_in(dir)
        .map_err(|_| "无法写入程序所在目录，请检查目录权限和磁盘空间")?;
    let mut hash = Sha256::new();
    let mut buf = [0u8; 65536];
    let mut total = 0;
    let mut last = 0;
    loop {
        let n = input.read(&mut buf).map_err(|_| "下载中断，请重试")?;
        if n == 0 {
            break;
        }
        total += n as u64;
        if total > release.size {
            return Err(INVALID.into());
        }
        hash.update(&buf[..n]);
        file.write_all(&buf[..n])?;
        let percent = total * 100 / release.size;
        if percent != last {
            progress(percent);
            last = percent;
        }
    }
    if total != release.size || hex(&hash.finalize()) != release.sha256 {
        return Err("下载文件不完整或校验失败，原版本未更改".into());
    }
    file.as_file().sync_all()?;
    Ok(file.into_temp_path())
}

// Windows allows a running image to be renamed, but not overwritten. Keep one rollback
// copy next to the program. Staging on the same volume avoids a partial file at the launch path.
fn replace(exe: &Path, staged: tempfile::TempPath) -> Result<()> {
    let backup = exe.with_extension("exe.xiaowo-previous");
    fs::rename(exe, &backup).map_err(|_| "无法替换程序，请检查目录写入权限或稍后重试")?;
    if staged.persist_noclobber(exe).is_err() {
        fs::rename(&backup, exe)
            .map_err(|_| "未能恢复旧版，请将程序目录中的 .exe.xiaowo-previous 改回 .exe")?;
        return Err("安装失败，已恢复原版本".into());
    }
    Ok(())
}

fn install(version: &str, progress: tauri::ipc::Channel<u64>) -> Result<()> {
    let client = client()?;
    let release = latest(&client)?
        .filter(|r| r.version == version)
        .ok_or("可用版本已变化，请重新检查更新")?;
    let response = client
        .get(format!("{ORIGIN}/Xiaowo.exe?v={version}"))
        .send()
        .map_err(|_| OFFLINE)?;
    if response.status() != 200 || response.content_length().is_some_and(|n| n != release.size) {
        return Err("更新包不可用，请重新检查更新".into());
    }
    let exe = std::env::current_exe()?;
    let staged = stage(
        response,
        &release,
        exe.parent().ok_or("未找到程序目录")?,
        |n| {
            let _ = progress.send(n);
        },
    )?;
    replace(&exe, staged)
}

#[tauri::command]
pub async fn install_update(
    app: tauri::AppHandle,
    version: String,
    progress: tauri::ipc::Channel<u64>,
) -> std::result::Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || {
        let _lock = INSTALL
            .try_lock()
            .map_err(|_| "正在更新，请稍候".to_string())?;
        install(&version, progress).map_err(|e| e.to_string())?;
        app.restart()
    })
    .await
    .map_err(|_| "无法完成更新，请重试".to_string())?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compare_releases() -> Result<()> {
        assert!(newer("1.0.0-rc.10", "1.0.0-rc.5")?);
        assert!(newer("1.0.0", "1.0.0-rc.10")?);
        assert!(!newer("1.0.0+other", "1.0.0")?);
        assert!(!newer("1.0.0-rc.5", "1.0.0")?);
        assert!(newer("invalid", "1.0.0").is_err());
        Ok(())
    }

    fn sample(bytes: &[u8]) -> Release {
        Release {
            product: "xiaowo-windows-x64".into(),
            version: "1.0.0".into(),
            size: bytes.len() as u64,
            sha256: hex(&Sha256::digest(bytes)),
            notes: String::new(),
        }
    }

    #[test]
    fn incomplete_or_altered_download_never_installs() -> Result<()> {
        let dir = tempfile::tempdir()?;
        for invalid in ["ne", "bad", "new!"] {
            assert!(stage(invalid.as_bytes(), &sample(b"new"), dir.path(), |_| {}).is_err());
        }
        assert_eq!(fs::read_dir(dir.path())?.count(), 0);
        Ok(())
    }

    #[test]
    fn rollback_on_move_failure() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let exe = dir.path().join("小窝.exe");
        fs::write(&exe, b"old")?;
        let staged = stage(&b"new"[..], &sample(b"new"), dir.path(), |_| {})?;
        fs::remove_file(&staged)?;
        assert!(replace(&exe, staged).is_err());
        assert_eq!(fs::read(exe)?, b"old");
        Ok(())
    }

    #[test]
    fn replace_running_copy() -> Result<()> {
        // Exercise the Windows image lock in an isolated copy of the test runner.
        let exe = std::env::current_exe()?;
        if std::env::var_os("XIAOWO_TEST_CHILD").is_some()
            && exe.file_name() == Some(std::ffi::OsStr::new("小窝 test.exe"))
        {
            let path = stage(&b"new"[..], &sample(b"new"), exe.parent().unwrap(), |_| {})?;
            return replace(&exe, path);
        }
        let dir = tempfile::tempdir()?;
        let copy = dir.path().join("小窝 test.exe");
        fs::copy(&exe, &copy)?;
        let status = std::process::Command::new(&copy)
            .env("XIAOWO_TEST_CHILD", "1")
            .args(["--exact", "updates::tests::replace_running_copy"])
            .status()?;
        assert!(status.success());
        assert_eq!(fs::read(&copy)?, b"new");
        assert_eq!(
            fs::metadata(copy.with_extension("exe.xiaowo-previous"))?.len(),
            fs::metadata(exe)?.len()
        );
        Ok(())
    }

    #[test]
    #[ignore = "release check against the locally signed or published files"]
    fn signed_release() -> Result<()> {
        let dir = std::path::PathBuf::from(
            std::env::var_os("XIAOWO_TEST_RELEASE").ok_or("set release path")?,
        );
        let bytes = fs::read(dir.join("latest.json"))?;
        let release = verify(&bytes)?;
        assert_eq!(release.version, CURRENT);
        let tmp = tempfile::tempdir()?;
        let mut progress = 0;
        let _file = stage(
            fs::File::open(dir.join("Xiaowo.exe"))?,
            &release,
            tmp.path(),
            |n| progress = n,
        )?;
        assert_eq!(progress, 100);
        let mut envelope: Value = serde_json::from_slice(&bytes)?;
        envelope["payload"] = json!(STANDARD.encode(b"{}"));
        assert!(verify(&serde_json::to_vec(&envelope)?).is_err());
        Ok(())
    }
}
