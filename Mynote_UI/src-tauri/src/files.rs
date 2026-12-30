use crate::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use rfd::FileDialog;
use sha2::{Digest, Sha256};
use std::{
    collections::HashSet,
    fs,
    io::{Cursor, Write},
};

const LIMIT: usize = 16 * 1024 * 1024;
pub const PREFIX: &str = "http://xwasset.localhost/";

fn decode(bytes: &[u8]) -> Result<String> {
    if bytes.len() > LIMIT || bytes.contains(&0) {
        return Err("超过 16 MB 或包含二进制内容".into());
    }
    if let Ok(text) = std::str::from_utf8(bytes) {
        return Ok(text.trim_start_matches('\u{feff}').into());
    }
    let (text, errors) = encoding_rs::GBK.decode_without_bom_handling(bytes);
    if errors || bytes.starts_with(&[239, 187, 191]) {
        return Err("无法按 UTF-8 或 GBK 解码".into());
    }
    Ok(text.into_owned())
}

pub fn pick() -> Result<Value> {
    let paths = FileDialog::new()
        .add_filter("文档", &["md", "markdown", "txt"])
        .pick_files()
        .unwrap_or_default();
    let mut list = vec![];
    for path in paths {
        let name = path.file_name().unwrap_or_default().to_string_lossy();
        let title = path
            .file_stem()
            .unwrap_or_default()
            .to_string_lossy()
            .chars()
            .take(200)
            .collect::<String>();
        let doc = (|| -> Result<String> {
            if !matches!(
                path.extension()
                    .unwrap_or_default()
                    .to_string_lossy()
                    .to_lowercase()
                    .as_str(),
                "md" | "markdown" | "txt"
            ) {
                return Err("不支持此格式".into());
            }
            if fs::metadata(&path)?.len() > LIMIT as u64 {
                return Err("文件超过 16 MB".into());
            }
            decode(&fs::read(path.as_path())?)
        })();
        list.push(match doc {
            Ok(content) => json!({"name":name,"title":title,"content":content}),
            Err(e) => json!({"name":name,"error":e.to_string()}),
        })
    }
    Ok(json!(list))
}

pub fn image(c: &Connection, data: &str) -> Result<Value> {
    if data.len() > LIMIT * 2 {
        return Err("图片过大".into());
    }
    let bytes = STANDARD.decode(data)?;
    if bytes.len() > LIMIT {
        return Err("图片超过 16 MB".into());
    }
    let ext = kind(&bytes)?;
    let uid = digest(&bytes);
    c.execute(
        "INSERT INTO assets VALUES(?,?,?,1) ON CONFLICT(uid) DO UPDATE SET original=1",
        params![uid, ext, bytes],
    )?;
    Ok(json!(format!("{PREFIX}{uid}")))
}
pub fn kind(bytes: &[u8]) -> Result<&'static str> {
    let ext = if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        "png"
    } else if bytes.starts_with(b"\xff\xd8\xff") {
        "jpeg"
    } else if bytes.starts_with(b"GIF8") {
        "gif"
    } else if bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP") {
        "webp"
    } else {
        return Err("仅支持 PNG、JPEG、GIF、WebP".into());
    };
    Ok(ext)
}

pub fn attachment(c: &Connection, uid: &str) -> Result<(String, Vec<u8>)> {
    if uid.starts_with("upload/image/") {
        let key: String = c.query_row(
            "SELECT uid FROM asset_links WHERE url=?",
            [format!("/{uid}")],
            |r| r.get(0),
        )?;
        return attachment(c, &key);
    }
    if uid.len() != 64 || !uid.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err("无效图片".into());
    }
    let (ext, data): (String, Vec<u8>) =
        c.query_row("SELECT kind,bytes FROM assets WHERE uid=?", [uid], |r| {
            Ok((r.get(0)?, r.get(1)?))
        })?;
    if digest(&data) != uid {
        return Err("图片校验失败".into());
    }
    Ok((ext, data))
}

pub fn digest(bytes: &[u8]) -> String {
    Sha256::digest(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}
fn filename(title: &str) -> String {
    let name = title
        .chars()
        .take(75)
        .map(|c| {
            if c.is_control() || r#"\/:*?"<>|"#.contains(c) {
                '_'
            } else {
                c
            }
        })
        .collect::<String>();
    let name = name.trim_matches([' ', '.']);
    let stem = name.split('.').next().unwrap_or("").trim().to_uppercase();
    if name.is_empty() {
        "未命名笔记".into()
    } else if matches!(
        stem.as_str(),
        "CON" | "PRN" | "AUX" | "NUL" | "CONIN$" | "CONOUT$"
    ) || (stem.len() == 4
        && (stem.starts_with("COM") || stem.starts_with("LPT"))
        && stem.ends_with(|c: char| c.is_ascii_digit()))
    {
        format!("_{name}")
    } else {
        name.into()
    }
}
#[cfg(test)]
thread_local! {
    pub static EXPORT_DIR:tempfile::TempDir=tempfile::tempdir().unwrap();
}
pub fn export(c: &Connection, q: &Value) -> Result<Value> {
    let ext = if q["txt"] == true { "txt" } else { "md" };
    let mut docs: Vec<Fields> = vec![];
    if !q["draft"].is_null() {
        docs.push(serde_json::from_value(q["draft"].clone())?)
    } else if let Some(selected) = q.get("selected") {
        let rows = https::items(selected)?;
        if rows.is_empty() || rows.len() > 50 {
            return Err("请选择当前页的笔记".into());
        }
        let tx = c.unchecked_transaction()?;
        for item in rows {
            let note = store::get(&tx, https::number(&item["id"])?)?;
            if note["uid"] != item["uid"] || note["rev"] != item["rev"] {
                return Err("所选笔记已变化，请重新选择".into());
            }
            docs.push(serde_json::from_value(note["fields"].clone())?);
        }
        tx.commit()?;
    } else if let Some(id) = q["id"].as_i64() {
        docs.push(serde_json::from_value(
            store::get(c, id)?["fields"].clone(),
        )?)
    } else {
        let mut stmt=c.prepare("SELECT fields FROM notes WHERE (?1 AND uid IN (SELECT uid FROM outbox)) OR (NOT ?1 AND json_extract(fields,'$.deleted')=0) ORDER BY id")?;
        for row in stmt.query_map([q["pending"] == true], |r| r.get::<_, String>(0))? {
            docs.push(serde_json::from_str(&row?)?)
        }
    }
    if docs.is_empty() {
        return Err("没有可导出的笔记".into());
    }
    let with_images = q["images"] == true;
    let zip = with_images || (q["id"].is_null() && q["draft"].is_null());
    let suffix = if zip { "zip" } else { ext };
    let title = if docs.len() > 1 {
        "栖迟笔记"
    } else {
        &docs[0].title
    };
    #[cfg(test)]
    let path = EXPORT_DIR.with(|dir| dir.path().join(format!("{}.{suffix}", filename(title))));
    #[cfg(not(test))]
    let Some(path) = FileDialog::new()
        .set_title("另存为明文文件")
        .add_filter(suffix, &[suffix])
        .set_file_name(format!("{}.{suffix}", filename(title)))
        .save_file()
    else {
        return Ok(Value::Null);
    };
    if !path
        .extension()
        .unwrap_or_default()
        .to_string_lossy()
        .eq_ignore_ascii_case(suffix)
    {
        return Err("扩展名不匹配".into());
    }
    let mut missing = HashSet::new();
    let re = regex::Regex::new(r"http://xwasset\.localhost/[a-f0-9]{64}|!\[[^\]]*\]\(([^)]+)\)")?;
    let mut archive = zip::ZipWriter::new(Cursor::new(Vec::new()));
    let opt = zip::write::SimpleFileOptions::default();
    let mut names = HashSet::new();
    let mut images = HashSet::new();
    for doc in docs {
        let mut content = doc.content.clone();
        for m in re.captures_iter(&doc.content) {
            let url = m.get(1).unwrap_or(m.get(0).unwrap()).as_str();
            if !(url.starts_with(PREFIX) || url.starts_with("/upload/image/")) || !with_images {
                missing.insert(url.to_string());
                continue;
            }
            let key = url
                .strip_prefix(PREFIX)
                .unwrap_or_else(|| url.trim_start_matches('/'));
            if let Ok((kind, data)) = attachment(c, key) {
                let uid = digest(&data);
                let relative = format!("assets/{uid}.{kind}");
                if images.insert(uid.to_string()) {
                    archive.start_file(&relative, opt)?;
                    archive.write_all(&data)?;
                }
                content = content.replace(url, &relative);
            } else {
                missing.insert(url.to_string());
            }
        }
        if !zip {
            if missing.iter().any(|url| url.starts_with(PREFIX)) {
                return Err("本篇含本机图片，请选择「含图片 ZIP」导出".into());
            }
            vault::atomic(&path, content.as_bytes())?;
            return Ok(json!(missing.len()));
        }
        let stem = filename(&doc.title);
        let mut name = format!("{stem}.{ext}");
        let mut i = 1;
        while !names.insert(name.to_lowercase()) {
            i += 1;
            name = format!("{stem} ({i}).{ext}")
        }
        archive.start_file(name, opt)?;
        archive.write_all(content.as_bytes())?;
    }
    if !missing.is_empty() {
        archive.start_file("assets/missing.txt", opt)?;
        for m in &missing {
            writeln!(archive, "{m}")?
        }
    }
    vault::atomic(&path, &archive.finish()?.into_inner())?;
    Ok(json!(missing.len()))
}

#[test]
fn formats() {
    assert_eq!(decode(b"\xef\xbb\xbfhello").unwrap(), "hello");
    assert_eq!(decode(&[0xd6, 0xd0]).unwrap(), "中");
    assert!(decode(&[0xff]).is_err());
    assert_eq!(filename("con.txt "), "_con.txt");
    assert_eq!(filename("a/b:c"), "a_b_c");
}
