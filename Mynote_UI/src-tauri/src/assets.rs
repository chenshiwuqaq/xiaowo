use crate::https::{items, number, string, Cloud};
use crate::*;
use regex::Regex;
use reqwest::blocking::multipart::{Form, Part};
use std::sync::LazyLock;
static LOCAL: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"http://xwasset\.localhost/([0-9a-f]{64})").unwrap());
static UPLOAD: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^/upload/image/[0-9-]+/[a-f0-9-]{36}\.(jpeg|jpg|gif|png|webp)$").unwrap()
});

// Known links can be normalized without a network request, even during a later edit.
pub fn known_links(c: &Connection, body: &str) -> Result<String> {
    let mut result = body.to_owned();
    for capture in LOCAL.captures_iter(body) {
        if let Some(link) = c
            .query_row(
                "SELECT url FROM asset_links WHERE uid=? AND url IS NOT NULL",
                [&capture[1]],
                |r| r.get::<_, String>(0),
            )
            .optional()?
        {
            result = result.replace(&capture[0], &link);
        }
    }
    Ok(result)
}

pub fn missing(c: &Connection, body: &str) -> Result<Vec<String>> {
    static IMAGE: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"!\[[^\]]*\]\((/upload/image/[^)]+)\)").unwrap());
    let mut absent = Vec::new();
    for capture in IMAGE.captures_iter(body) {
        if !c
            .prepare("SELECT 1 FROM asset_links JOIN assets USING(uid) WHERE url=?")?
            .exists([&capture[1]])?
            && !absent.iter().any(|v| v == &capture[1])
        {
            absent.push(capture[1].to_string());
        }
    }
    Ok(absent)
}

pub fn canonical(c: &Connection, api: &Cloud, body: &str) -> Result<String> {
    let mut result = body.to_string();
    for capture in LOCAL.captures_iter(body) {
        let sha = &capture[1];
        c.execute(
            "INSERT OR IGNORE INTO asset_links(uid,asset_uid) VALUES(?,?)",
            params![sha, uuid()],
        )?;
        let (id, url): (String, Option<String>) = c.query_row(
            "SELECT asset_uid,url FROM asset_links WHERE uid=?",
            [sha],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?;
        let link = if let Some(link) = url {
            link
        } else {
            let (ext, bytes) = files::attachment(c, sha)?;
            let len = bytes.len();
            let part = Part::bytes(bytes)
                .file_name(format!("image.{ext}"))
                .mime_str(&format!("image/{ext}"))?;
            let form = Form::new().text("assetUid", id.clone()).part("file", part);
            cloud::online(c)?;
            if !protocol::may_upload(c)? {
                return Err("上传已暂停".into());
            }
            let info = api.send(api.request("POST", "/sync/v1/assets")?.multipart(form))?;
            let link = string(&info["url"])?;
            if info["assetUid"] != id
                || info["sha256"] != sha
                || number(&info["size"])? != len as i64
                || !UPLOAD.is_match(link)
            {
                return Err("云端图片校验失败".into());
            }
            c.execute(
                "UPDATE asset_links SET url=? WHERE uid=?",
                params![link, sha],
            )?;
            link.into()
        };
        result = result.replace(&capture[0], &link);
    }
    if result.contains(files::PREFIX) {
        return Err("本机资源引用不完整".into());
    }
    Ok(result)
}

pub fn cache(c: &Connection, api: &Cloud, target: Option<i64>) -> Result<Value> {
    let v: i64 = c.query_row("SELECT protocol FROM cloud_state", [], |r| r.get(0))?;
    if v != 1 {
        return Err("当前服务尚未提供授权图片清单".into());
    }
    let wanted = if let Some(id) = target {
        Some(missing(
            c,
            string(&store::get(c, id)?["fields"]["content"])?,
        )?)
    } else {
        None
    };
    let mut cursor = String::new();
    let mut count = 0;
    loop {
        cloud::online(c)?;
        let data = api.get(&format!("/sync/v1/assets?after={cursor}"))?;
        let rows = items(&data)?;
        for item in rows {
            let id = uuid::Uuid::parse_str(string(&item["assetUid"])?)?.to_string();
            if id <= cursor {
                return Err("资源清单未向前推进".into());
            }
            cursor = id.clone();
            let sha = string(&item["sha256"])?;
            let link = string(&item["url"])?;
            if wanted
                .as_ref()
                .is_some_and(|urls| !urls.iter().any(|url| url == link))
            {
                continue;
            }
            if !UPLOAD.is_match(link) {
                return Err("图片位置异常".into());
            }
            c.execute(
                "INSERT OR IGNORE INTO asset_links VALUES(?,?,?)",
                params![sha, id, link],
            )?;
            if c.prepare("SELECT 1 FROM assets WHERE uid=?")?
                .exists([sha])?
            {
                continue;
            }
            cloud::online(c)?;
            if target.is_none()
                && !c
                    .prepare("SELECT 1 FROM workspace WHERE json_extract(prefs,'$.download')=1")?
                    .exists([])?
            {
                return Ok(json!(count));
            }
            let response = api
                .request("GET", &format!("/sync/v1/assets/{id}"))?
                .send()
                .map_err(|_| "下载图片失败")?;
            if response.status() == 401 {
                return Err(https::EXPIRED.into());
            }
            if response.status() != 200 {
                return Err("图片暂不可用".into());
            }
            let bytes = https::bytes(response, 16 * 1024 * 1024)?;
            if number(&item["size"])? != bytes.len() as i64 || files::digest(&bytes) != sha {
                return Err("图片校验失败".into());
            }
            let ext = files::kind(&bytes)?;
            c.execute(
                "INSERT OR IGNORE INTO assets VALUES(?,?,?,0)",
                params![sha, ext, bytes],
            )?;
            count += 1;
        }
        if rows.len() < 100 {
            break;
        }
    }
    Ok(json!(count))
}
