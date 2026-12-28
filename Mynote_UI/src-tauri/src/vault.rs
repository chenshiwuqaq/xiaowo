use crate::*;
use std::io::Write;
use std::{
    fs,
    path::Path,
    ptr::{null, null_mut},
};
use windows_sys::Win32::{Foundation::LocalFree, Security::Cryptography::*};

pub fn protect(data: &[u8], seal: bool) -> Result<Vec<u8>> {
    let input = CRYPT_INTEGER_BLOB {
        cbData: data.len().try_into()?,
        pbData: data.as_ptr() as *mut u8,
    };
    let mut output = CRYPT_INTEGER_BLOB::default();
    // DPAPI owns the output buffer. No LOCAL_MACHINE flag: only the current Windows account can open it.
    unsafe {
        let ok = if seal {
            CryptProtectData(
                &input,
                null(),
                null(),
                null(),
                null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut output,
            )
        } else {
            CryptUnprotectData(
                &input,
                null_mut(),
                null(),
                null(),
                null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut output,
            )
        };
        if ok == 0 {
            return Err("无法打开 Windows 凭据".into());
        }
        let bytes = std::slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
        LocalFree(output.pbData.cast());
        Ok(bytes)
    }
}

pub fn atomic(path: &Path, data: &[u8]) -> Result<()> {
    let mut tmp = tempfile::NamedTempFile::new_in(path.parent().ok_or("无效位置")?)?;
    tmp.write_all(data)?;
    tmp.as_file().sync_all()?;
    tmp.persist(path)?;
    Ok(())
}
pub fn remember(root: &Path, id: u8) -> Result<()> {
    atomic(&root.join("session"), &protect(&[id], true)?)
}
pub fn session(root: &Path) -> Result<u8> {
    let path = root.join("session");
    if !path.try_exists()? {
        return Ok(0);
    }
    let id = protect(&fs::read(path)?, false)?;
    Ok(*id.first().ok_or("凭据无效")?)
}
pub fn connect(path: &Path, key: &[u8]) -> Result<Connection> {
    if key.len() != 32 {
        return Err("密钥异常".into());
    }
    let c = Connection::open(path)?;
    let hex: String = key.iter().map(|b| format!("{b:02x}")).collect();
    c.execute_batch(&format!(
        "PRAGMA key=\"x'{hex}'\"; PRAGMA temp_store=MEMORY; PRAGMA foreign_keys=ON;"
    ))?;
    let cipher: String = c.query_row("PRAGMA cipher_version", [], |r| r.get(0))?;
    if cipher.is_empty() {
        return Err("SQLCipher 不可用".into());
    }
    let version: i64 = c.query_row("PRAGMA user_version", [], |r| r.get(0))?;
    if version > 5 {
        return Err("本机库版本较高，请升级".into());
    }
    Ok(c)
}
#[test]
fn encrypted_backup_reopens() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let dir = tmp.path();
    let mut c = open(dir)?;
    simulation::sync(&mut c)?;
    backup(dir, &c)?;
    let path = fs::read_dir(dir)?
        .flatten()
        .find(|p| p.file_name().to_string_lossy().starts_with("backup-"))
        .unwrap()
        .path();
    for db in [&path, &dir.join("workspace.db")] {
        assert!(!fs::read(db)?.starts_with(b"SQLite format 3"));
        assert!(connect(db, &[0u8; 32]).is_err());
    }
    let key = protect(&fs::read(dir.join("key.dpapi"))?, false)?;
    let dest = connect(&path, &key)?;
    assert_eq!(store::list(&dest, &json!({"term":"春日实验"}))?[0]["id"], 1);
    Ok(())
}
pub fn backup(dir: &Path, c: &Connection) -> Result<()> {
    let key = protect(&fs::read(dir.join("key.dpapi"))?, false)?;
    let temp = tempfile::NamedTempFile::new_in(dir)?;
    {
        let mut dest = connect(temp.path(), &key)?;
        rusqlite::backup::Backup::new(c, &mut dest)?.run_to_completion(
            128,
            std::time::Duration::from_millis(5),
            None,
        )?;
    }
    let check = connect(temp.path(), &key)?;
    let integrity: String = check.query_row("PRAGMA integrity_check", [], |r| r.get(0))?;
    if integrity != "ok" {
        return Err("备份校验失败".into());
    }
    drop(check);
    temp.persist(dir.join(format!("backup-{}.db", now())))?;
    Ok(())
}
pub fn open(dir: &Path) -> Result<Connection> {
    open_workspace(dir, true)
}
pub fn reopen(dir: &Path) -> Result<Connection> {
    let key = protect(&fs::read(dir.join("key.dpapi"))?, false)?;
    let c = connect(&dir.join("workspace.db"), &key)?;
    c.busy_timeout(std::time::Duration::from_secs(5))?;
    Ok(c)
}
pub fn open_workspace(dir: &Path, demo: bool) -> Result<Connection> {
    fs::create_dir_all(dir)?;
    let file = dir.join("workspace.db");
    let keyfile = dir.join("key.dpapi");
    if !keyfile.try_exists()? && !file.try_exists()? {
        let mut bytes = [0u8; 32];
        unsafe {
            if BCryptGenRandom(
                null_mut(),
                bytes.as_mut_ptr(),
                32,
                BCRYPT_USE_SYSTEM_PREFERRED_RNG,
            ) != 0
            {
                return Err("无法生成库密钥".into());
            }
        }
        atomic(&keyfile, &protect(&bytes, true)?)?;
    }
    let key = protect(&fs::read(keyfile)?, false)?;
    let mut c = connect(&file, &key)?;
    c.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=FULL; PRAGMA cache_size=-98304;")?;
    let version = c.query_row("PRAGMA user_version", [], |r| r.get::<_, i64>(0))?;
    if version == 0 {
        let tx = c.transaction()?;
        tx.execute_batch(include_str!("schema.sql"))?;
        tx.execute("INSERT INTO workspace(id,device) VALUES(1,?)", [uuid()])?;
        if demo {
            simulation::seed(&tx)?;
        }
        tx.commit()?;
    }
    if version < 2 {
        if version != 0 {
            backup(dir, &c)?;
        }
        let tx = c.transaction()?;
        tx.execute_batch(
            "ALTER TABLE conflicts ADD COLUMN draft TEXT;
            CREATE INDEX notes_recent ON notes(json_extract(fields,'$.top') DESC,modified DESC,id DESC);
            CREATE INDEX writing_note ON writing_events(uid,rev);
            PRAGMA user_version=2;",
        )?;
        tx.commit()?;
    }
    if version < 3 {
        if version == 2 {
            backup(dir, &c)?;
        }
        let tx = c.transaction()?;
        tx.execute_batch(include_str!("cloud.sql"))?;
        tx.commit()?;
    }
    if version < 4 {
        if version == 3 {
            backup(dir, &c)?;
        }
        let tx = c.transaction()?;
        tx.execute_batch(include_str!("queue.sql"))?;
        tx.commit()?;
    }
    if version < 5 {
        if version == 4 {
            backup(dir, &c)?;
        }
        let tx = c.transaction()?;
        tx.execute_batch("CREATE TABLE IF NOT EXISTS desk_cache(name TEXT PRIMARY KEY, data TEXT NOT NULL); PRAGMA user_version=5;")?;
        if version == 0 && demo {
            tx.execute("INSERT INTO desk_cache VALUES('guide','1')", [])?;
        }
        tx.commit()?;
    }
    Ok(c)
}

// 备份只读打开，按篇还原为新笔记，绝不整库覆盖当前工作区。
pub fn backups(dir: &Path) -> Result<Value> {
    let mut times = vec![];
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        let name = entry.file_name();
        if let Some(time) = name
            .to_str()
            .and_then(|n| n.strip_prefix("backup-"))
            .and_then(|n| n.strip_suffix(".db"))
            .and_then(|n| n.parse::<i64>().ok())
        {
            times.push(time);
        }
    }
    times.sort_unstable_by(|a, b| b.cmp(a));
    Ok(json!(times))
}
pub fn contents(dir: &Path, time: i64) -> Result<Value> {
    let path = dir.join(format!("backup-{time}.db"));
    if !path.is_file() {
        return Err("备份不存在".into());
    }
    let key = protect(&fs::read(dir.join("key.dpapi"))?, false)?;
    let source = connect(&path, &key)?;
    source.execute_batch("PRAGMA query_only=ON")?;
    let mut stmt = source.prepare("SELECT fields,modified FROM notes ORDER BY modified DESC")?;
    let rows = stmt
        .query_map([], |r| {
            Ok(json!({"fields":parse(r.get(0)?)?,"time":r.get::<_,i64>(1)?}))
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(json!(rows))
}
