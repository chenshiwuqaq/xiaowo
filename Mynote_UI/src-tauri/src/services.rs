//! Desktop adapters for the authenticated, first-party application APIs.
use crate::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use https::{number, string, Cloud};
use std::time::Duration;

pub fn cache(db: &Connection, q: &Value) -> Result<Value> {
    let name = string(&q["name"])?;
    if !matches!(name, "diagrams" | "guide") {
        return Err("不能缓存此数据".into());
    }
    if let Some(data) = q.get("data") {
        let raw = data.to_string();
        if raw.len() > 16 * 1024 * 1024 {
            return Err("缓存超过 16 MB，请先清理旧图".into());
        }
        db.execute(
            "INSERT OR REPLACE INTO desk_cache VALUES(?,?)",
            params![name, raw],
        )?;
    }
    Ok(db
        .query_row("SELECT data FROM desk_cache WHERE name=?", [name], |r| {
            parse(r.get(0)?)
        })
        .optional()?
        .unwrap_or(Value::Null))
}
pub fn check_ids(db: &Connection, q: &Value) -> Result<()> {
    let data = &q["data"];
    if matches!(
        q["url"].as_str(),
        Some("/ai/notes" | "/ai/tools/run" | "/ai/tools/agent")
    ) {
        if data["sources"].as_array().is_some_and(|sources| {
            sources
                .iter()
                .any(|s| !s["id"].is_null() || !s["content"].is_string())
        }) {
            return Err("请确认本机笔记内容后发送".into());
        }
    }
    if q["url"].as_str().is_some_and(|url| url.ends_with("/platform/save")) && !data["target"].is_null() {
        let ready = db.query_row(
            "SELECT EXISTS(SELECT 1 FROM notes n WHERE server_id=? AND cloud=?
            AND json_extract(fields,'$.deleted')=0 AND NOT EXISTS (SELECT 1 FROM outbox o WHERE o.uid=n.uid)
            AND NOT EXISTS (SELECT 1 FROM conflicts c WHERE c.uid=n.uid))",
            params![number(&data["target"])?,number(&data["baseRev"])?], |r|r.get::<_,bool>(0))?;
        if !ready {
            return Err("请先同步目标笔记并处理本地冲突，再重新预览（4091）".into());
        }
    }
    let ids = data
        .get("noteIds")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .chain(
            [&data["noteId"], &q["params"]["noteId"]]
                .into_iter()
                .filter(|v| !v.is_null()),
        );
    for id in ids {
        if !db.query_row("SELECT EXISTS(SELECT 1 FROM notes WHERE server_id=? AND json_extract(fields,'$.deleted')=0)",[number(id)?],|r|r.get::<_,bool>(0))?{
            return Err("需要本账号已同步的云端笔记".into())
        }
    }
    Ok(())
}
fn allowed(method: &str, path: &str) -> bool {
    if !path.starts_with('/') || path.len() > 160 {
        return false;
    }
    let mut parts = Vec::new();
    for s in path[1..].split('/') {
        if s.is_empty()
            || !s
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"_-.:".contains(&b))
            || s.contains("..")
            || s == "."
        {
            return false;
        }
        parts.push(if s.bytes().all(|b| b.is_ascii_digit()) {
            "#"
        } else {
            s
        });
    }
    match (method, parts.join("/").as_str()) {
        (
            "GET",
            "user/growth"
            | "auth/providers"
            | "user/profile"
            | "diagram/list"
            | "diagram/#"
            | "ai/status"
            | "ai/config/list"
            | "ai/knowledge"
            | "ai/references"
            | "ai/sessions"
            | "ai/session/#/messages"
            | "ai/tools"
            | "ai/tools/mine"
            | "ai/tools/catalog"
            | "ai/tools/grants"
            | "ai/tools/arguments"
            | "market/list"
            | "market/rankings"
            | "market/random"
            | "market/mine"
            | "market/#"
            | "extensions"
            | "extensions/connections"
            | "folder/tree"
            | "extensions/#/platform"
            | "extensions/#/platform/targets"
            | "extensions/logs"
            | "extensions/#/comments"
            | "extensions/#/download",
        ) => true,
        (
            "POST",
            "file/upload"
            | "ai/config/save"
            | "ai/config/test"
            | "ai/completion"
            | "ai/suggest"
            | "ai/action"
            | "ai/rewrite"
            | "ai/notes"
            | "ai/knowledge/adopt"
            | "ai/references/bind"
            | "ai/diagram"
            | "ai/diagram/save"
            | "ai/tools/run"
            | "ai/tools/agent"
            | "ai/tools/agent/resume"
            | "ai/tools/mine"
            | "ai/tools/trial"
            | "market"
            | "market/#/like"
            | "market/#/use"
            | "market/#/rebind/#"
            | "market/#/comments"
            | "extensions/connections"
            | "extensions/#/simulate"
            | "extensions/inspect"
            | "extensions/#/platform/connection"
            | "extensions/#/platform/call"
            | "extensions/#/platform/parse"
            | "extensions/#/platform/save"
            | "extensions/#/platform/pick"
            | "extensions/upload"
            | "extensions/discover"
            | "extensions/mcp"
            | "extensions/#/like"
            | "extensions/#/comments",
        ) => true,
        (
            "PUT",
            "user/growth/title"
            | "user/profile"
            | "user/password"
            | "user/recovery"
            | "user/settings"
            | "user/guide"
            | "ai/config/#/default"
            | "ai/tools/mine/#"
            | "ai/tools/mine/#/toggle"
            | "ai/tools/arguments"
            | "ai/tools/grants"
            | "market/#"
            | "market/#/status"
            | "extensions/#/binding"
            | "extensions/#/enabled"
            | "extensions/#/publish"
            | "extensions/#/install",
        ) => true,
        (
            "DELETE",
            "diagram/#"
            | "ai/config/#"
            | "ai/session/#"
            | "ai/references/bind"
            | "ai/tools/mine/#"
            | "market/#"
            | "market/comments/#"
            | "extensions/#"
            | "extensions/connections/#"
            | "extensions/#/install"
            | "extensions/comments/#",
        ) => true,
        _ => method == "GET" && matches!(parts.as_slice(), ["ai", "tools", "affected", _]),
    }
}
pub fn request(api: &Cloud, q: &Value) -> Result<Value> {
    let method = string(&q["method"])?;
    let path = string(&q["url"])?;
    if !allowed(method, path) {
        return Err("此操作尚未开放".into());
    }
    let mut destination = reqwest::Url::parse("https://localhost")?;
    if let Some(params) = q["params"].as_object() {
        for (k, v) in params {
            if v.is_null() {
                continue;
            }
            if !(v.is_string() || v.is_boolean() || v.is_number()) {
                return Err("查询参数异常".into());
            }
            destination
                .query_pairs_mut()
                .append_pair(k, v.as_str().unwrap_or(&v.to_string()));
        }
    }
    let suffix = destination
        .query()
        .map(|s| format!("?{s}"))
        .unwrap_or_default();
    let mut req = api
        .request(method, &format!("{path}{suffix}"))?
        .timeout(Duration::from_secs(if path.starts_with("/ai/") {
            200
        } else {
            60
        }));
    let data = &q["data"];

    if matches!(path, "/file/upload" | "/extensions/upload" | "/extensions/inspect") {
        use reqwest::blocking::multipart::{Form, Part};
        let file = string(&data["bytes"])?;
        if file.len() > 24 * 1024 * 1024 {
            return Err("文件过大".into());
        }
        let (name, mime) = if path == "/file/upload" {
            match data["mime"].as_str() {
                Some("image/png") => ("avatar.png", "image/png"),
                Some("image/jpeg") => ("avatar.jpg", "image/jpeg"),
                Some("image/gif") => ("profile.gif", "image/gif"),
                Some("image/webp") => ("avatar.webp", "image/webp"),
                _ => return Err("请选择 PNG、JPEG 或 WebP 头像".into()),
            }
        } else {
            ("plugin.zip", "application/zip")
        };
        let mut form = Form::new().part(
            "file",
            Part::bytes(STANDARD.decode(file)?)
                .file_name(name)
                .mime_str(mime)?,
        );
        if path == "/file/upload" {
            form = form.text(
                "type",
                if data["type"] == "image" {
                    "image"
                } else {
                    "avatar"
                },
            )
        }
        req = req.multipart(form);
    } else if !data.is_null() {
        req = req.json(data)
    }
    if path.ends_with("/download") {
        let resp = req.send().map_err(|_| "插件包下载失败")?;
        if !resp.status().is_success() {
            return Err("未获得插件下载权限".into());
        }
        let bytes = https::bytes(resp, 16 * 1024 * 1024)?;
        if !bytes.starts_with(b"PK\x03\x04") {
            return Err("无效的插件包".into());
        }
        return Ok(json!(STANDARD.encode(bytes)));
    }
    let result = api.send(req)?;
    if path == "/user/profile" && number(&result["id"])? != api.auth.user {
        return Err("账号资料不匹配".into());
    }
    Ok(result)
}
#[test]
fn route_and_account_boundary() -> Result<()> {
    assert!(allowed("POST", "/extensions/3/platform/connection"));
    assert!(!allowed("GET", "/extensions/3/platform/connection"));
    assert!(!allowed("POST", "/extensions/3/platform/unknown"));
    assert!(allowed("POST", "/ai/notes"));
    assert!(!allowed("GET", "/ai/notes"));
    assert!(allowed("GET", "/extensions/5/comments"));
    for path in [
        "/auth/login",
        "/user/profile?x",
        "/ai/apply-rewrite",
        "//host",
        "/extensions/../notes",
        "/market/2%2f3",
        "/note/2",
        "/sync/v1/push",
    ] {
        for method in ["GET", "POST", "PUT", "DELETE"] {
            assert!(!allowed(method, path))
        }
    }
    let dir = tempfile::tempdir()?;
    let c = vault::open_workspace(dir.path(), false)?;
    assert!(check_ids(&c, &json!({"data":{"noteIds":[4]}})).is_err());
    for url in ["/ai/notes", "/ai/tools/run", "/ai/tools/agent"] {
        assert!(check_ids(&c, &json!({"url":url,"data":{"sources":[{"id":4}]}})).is_err());
        assert!(check_ids(&c, &json!({"url":url,"data":{"sources":[{"content":"草稿"}]}})).is_ok());
    }
    cache(&c, &json!({"name":"diagrams","data":["合成图"]}))?;
    drop(c);
    let other = tempfile::tempdir()?;
    assert!(cache(
        &vault::open_workspace(other.path(), false)?,
        &json!({"name":"diagrams"})
    )?
    .is_null());
    assert_eq!(
        cache(
            &vault::open_workspace(dir.path(), false)?,
            &json!({"name":"diagrams"})
        )?,
        json!(["合成图"])
    );
    Ok(())
}
