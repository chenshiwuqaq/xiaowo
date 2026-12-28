//! Authenticated synchronization. Network I/O never holds the editor's mutex or a write transaction.
use crate::https::{items, number, string, Cloud, EXPIRED};
use crate::*;
use rusqlite::TransactionBehavior::Immediate;
use std::path::Path;

pub fn remember(root: &Path, c: &Cloud) -> Result<()> {
    let mut raw = vec![3];
    raw.extend(serde_json::to_vec(&c.auth)?);
    vault::atomic(&root.join("session"), &vault::protect(&raw, true)?)
}
pub fn restore(root: &Path) -> Result<Cloud> {
    let raw = vault::protect(&std::fs::read(root.join("session"))?, false)?;
    if raw.first() != Some(&3) {
        return Err("凭据已变更".into());
    }
    Cloud::restore(serde_json::from_slice(&raw[1..])?)
}
pub fn status(c: &Connection, cloud: &Cloud) -> Result<Value> {
    let mut info = store::status(c)?;
    let extra=c.query_row("SELECT protocol,writable,total,catalog,growth,complete,expired,
    (SELECT count(*) FROM notes WHERE server_id IS NOT NULL AND json_extract(base,'$.deleted')=0)
    FROM cloud_state",[],|r|{
   let growth=parse(r.get(4)?)?;
   Ok(json!({"name":cloud.auth.name,"protocol":r.get::<_,i64>(0)?,"canPush":r.get::<_,bool>(1)?,
      "total":r.get::<_,i64>(2)?,"catalog":parse(r.get(3)?)?,"xp":growth["xp"].as_i64().unwrap_or(0),
      "growth":growth,"checkedIn":growth["checkedIn"],"level":growth["level"],"complete":r.get::<_,bool>(5)?,
      "expired":r.get::<_,bool>(6)?,"downloaded":r.get::<_,i64>(7)?}))
 })?;
    info.as_object_mut()
        .unwrap()
        .extend(extra.as_object().unwrap().clone());
    info["writable"] = json!(info["canPush"] == true && info["prefs"]["upload"] == true);
    Ok(info)
}
pub fn online(c: &Connection) -> Result<()> {
    let (on, expired): (bool, bool) = c.query_row(
        "SELECT online,expired FROM workspace,cloud_state",
        [],
        |r| Ok((r.get(0)?, r.get(1)?)),
    )?;
    if expired {
        return Err(EXPIRED.into());
    }
    if !on {
        return Err("同步已暂停".into());
    }
    Ok(())
}

pub fn run(c: &mut Connection, cloud: &Cloud, op: &str, q: &Value) -> Result<Value> {
    online(c)?;
    let result = (|| -> Result<Value> {
        match op {
            "sync" => sync(c, cloud, q["full"] == true, q["target"].as_i64()),
            "copy" => copy(c, cloud, q),
            "catalogEdit" => edit_catalog(c, cloud, q),
            "tools" => {
                let tools = cloud.get("/ai/tools")?;
                Ok(Value::Array(
                    items(&tools)?
                        .iter()
                        .map(|tool| json!({"name":tool["name"],"id":tool["id"]}))
                        .collect(),
                ))
            }
            "historyPreview" | "restoreHistory" | "erase" => {
                protocol::history_action(c, cloud, op, q)
            }
            "assistant" => cloud.get("/ai/status"),
            "extensions" => {
                let data = cloud.get("/extensions")?;
                Ok(Value::Array(items(&data)?.iter().map(|item|json!({
                  "name":item["manifest"]["name"],"description":item["manifest"]["description"],
                  "installed":item["installed"],"enabled":item["enabled"]
                })).collect()))
            }
            "overview" => {
                let data = cloud.get("/home/overview")?;
                let stats = json!({"updated":now(),"todayWords":number(&data["todayWords"])?,
                    "noteCount":data["noteCount"],"streakDays":data["streakDays"],"dailyGoal":number(&data["dailyGoal"])?,"weather":data["weather"],
                    "trend":items(&data["trend"])?,"wordCalendar":items(&data["wordCalendar"])?});
                c.execute(
                    "INSERT OR REPLACE INTO home_cache VALUES(1,?)",
                    [stats.to_string()],
                )?;
                Ok(stats)
            }
            "equip" => {
                let g = cloud.send(
                    cloud
                        .request("PUT", "/user/growth/title")?
                        .json(&json!({"rank":number(&q["rank"])?})),
                )?;
                c.execute("UPDATE cloud_state SET growth=?", [g.to_string()])?;
                Ok(g)
            }
            "checkin" => {
                let g = cloud.send(cloud.request("POST", "/user/growth/check-in")?)?;
                c.execute("UPDATE cloud_state SET growth=?", [g.to_string()])?;
                Ok(g)
            }
            "history" => {
                let n = store::get(c, number(&q["id"])?)?;
                let id = number(&n["serverId"])?;
                cloud.get(&format!("/note/{id}/history"))
            }
            "settle" => protocol::retry_settlement(c, cloud),
            "cache" => crate::assets::cache(c, cloud, q["id"].as_i64()),
            _ => Err("操作无效".into()),
        }
    })();
    if result
        .as_ref()
        .err()
        .is_some_and(|e| e.to_string() == EXPIRED)
    {
        c.execute("UPDATE cloud_state SET expired=1", [])?;
    }
    result
}

fn edit_catalog(c: &Connection, api: &Cloud, q: &Value) -> Result<Value> {
    protocol::verify_write(c, api)?;
    let action = string(&q["action"])?;
    let path = match string(&q["entity"])? {
        "folder" => "/folder",
        "tag" => "/tag",
        "type" => "/user/note-types",
        _ => return Err("未知分类".into()),
    };
    let id = || number(&q["id"]);
    let (method, url) = match action {
        "create" => ("POST", path.to_string()),
        "update" => ("PUT", format!("{path}/{}", id()?)),
        "delete" if path != "/user/note-types" => ("DELETE", format!("{path}/{}", id()?)),
        "move" if path == "/folder" => ("PUT", "/folder/move".into()),
        _ => return Err("不支持的整理操作".into()),
    };
    let request = api.request(method, &url)?;
    let request = if method == "DELETE" {
        request
    } else if action == "move" {
        request.json(&json!({"id":id()?,"parentId":number(&q["data"]["parentId"])?}))
    } else {
        request.json(&q["data"])
    };
    online(c)?;
    api.send(request)?;
    Ok(Value::Null)
}

fn sync(c: &mut Connection, cloud: &Cloud, full: bool, target: Option<i64>) -> Result<Value> {
    let profile = cloud.get("/user/profile")?;
    if number(&profile["id"])? != cloud.auth.user {
        return Err("登录身份不一致，已停止同步".into());
    }
    while simulation::consume(c)? {}
    let boot = cloud.probe()?;
    if boot.is_null() {
        let last: i64 = c.query_row("SELECT protocol FROM cloud_state", [], |r| r.get(0))?;
        if last > 0 {
            return Err("同步服务不可用，已停止写入".into());
        }
        legacy(c, cloud, &profile, full)?;
    } else {
        if number(&boot["userId"])? != cloud.auth.user || boot["protocol"] != 1 {
            return Err("账号或同步协议不匹配".into());
        }
        protocol::sync(c, cloud, &boot, target)?;
    }
    match cloud.get("/user/growth") {
        Ok(g) => {
            c.execute("UPDATE cloud_state SET growth=?", [g.to_string()])?;
        }
        Err(e) if e.to_string() == EXPIRED => return Err(e),
        _ => {}
    }
    let tx = c.transaction_with_behavior(Immediate)?;
    tx.execute("UPDATE workspace SET last_sync=?", [now()])?;
    tx.execute("UPDATE cloud_state SET complete=1", [])?;
    let ids = tx
        .prepare("SELECT id FROM notes JOIN conflicts USING(uid)")?
        .query_map([], |r| r.get::<_, i64>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    tx.commit()?;
    Ok(json!(ids))
}

fn legacy(c: &mut Connection, cloud: &Cloud, profile: &Value, full: bool) -> Result<()> {
    let folders = cloud.get("/folder/tree")?;
    let list = cloud.get("/note/list")?;
    let normal = items(&list)?;
    let trash = cloud.get("/note/trash")?;
    let present = normal
        .iter()
        .chain(items(&trash)?.iter())
        .map(|row| number(&row["id"]))
        .collect::<Result<std::collections::HashSet<_>>>()?;
    let missing = c
        .prepare("SELECT server_id FROM legacy_seen")?
        .query_map([], |r| r.get::<_, i64>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?
        .into_iter()
        .filter(|id| !present.contains(id))
        .collect::<Vec<_>>();
    let tx = c.transaction_with_behavior(Immediate)?;
    tx.execute("DELETE FROM legacy_missing", [])?;
    for id in &missing {
        tx.execute("INSERT INTO legacy_missing VALUES(?)", [id])?;
    }
    tx.commit()?;
    let missing = missing.len();
    let tags = match cloud.get("/tag/list") {
        Ok(tags) => tags,
        Err(e) if e.to_string() == EXPIRED => return Err(e),
        _ => c.query_row("SELECT catalog FROM cloud_state", [], |r| parse(r.get(0)?))?["tags"]
            .clone(),
    };
    let catalog =
        json!({"folders":folders,"types":profile["noteTypes"],"tags":tags,"missing":missing});
    c.execute(
        "UPDATE cloud_state SET protocol=0,writable=0,catalog=?,total=?,complete=0",
        params![catalog.to_string(), normal.len()],
    )?;
    for (rows, deleted) in [(normal, false), (items(&trash)?, true)] {
        for row in rows {
            online(c)?;
            let id = number(&row["id"])?;
            let seen: Option<String> = c
                .query_row(
                    "SELECT signature FROM legacy_seen WHERE server_id=?",
                    [id],
                    |r| r.get(0),
                )
                .optional()?;
            // A timestamp is a download hint only. Never use it as a write precondition.
            let signature = files::digest(&serde_json::to_vec(&(deleted, row))?);
            if deleted && seen.is_none() {
                continue;
            }
            if !full && seen.as_ref() == Some(&signature) {
                continue;
            }
            let detail = cloud.get(&format!("/note/{id}"))?;
            if number(&detail["id"])? != id {
                return Err("远端笔记不匹配".into());
            }
            ingest(c, &detail, deleted, &signature)?;
        }
    }
    // A missing ID is not proof of erasure. Preserve it locally pending a v1 tombstone.
    Ok(())
}

pub fn fields(d: &Value, deleted: bool) -> Result<Value> {
    let tags = items(&d["tags"])?
        .iter()
        .map(|t| string(&t["name"]))
        .collect::<Result<Vec<_>>>()?;
    Ok(
        json!({"title":string(&d["title"])?,"content":string(&d["content"])?,
   "folderId":number(&d["folderId"])?.to_string(),"noteType":number(&d["noteType"])?,
   "tagNames":tags,"top":d["top"].as_bool().unwrap_or(false),"deleted":deleted}),
    )
}
fn ingest(c: &mut Connection, d: &Value, deleted: bool, signature: &str) -> Result<()> {
    let id = number(&d["id"])?;
    let raw = fields(d, deleted)?;
    let tx = c.transaction_with_behavior(Immediate)?;
    let old:Option<(String,i64,Value)>=tx.query_row("SELECT n.uid,coalesce(k.version,n.cloud),coalesce(k.remote,n.base) FROM notes n LEFT JOIN conflicts k USING(uid) WHERE server_id=?",[id],|r|Ok((r.get(0)?,r.get(1)?,parse(r.get(2)?)?))).optional()?;
    let (uid, rev, prev) = old.unwrap_or_else(|| (uuid(), 0, Value::Null));
    if prev != raw {
        tx.execute(
            "INSERT INTO inbox(uid,version,fields,server_id) VALUES(?,?,?,?)",
            params![uid, rev + 1, raw.to_string(), id],
        )?;
    }
    tx.execute(
        "INSERT OR REPLACE INTO legacy_seen VALUES(?,?)",
        params![id, signature],
    )?;
    tx.commit()?;
    while simulation::consume(c)? {}
    Ok(())
}

// Legacy server has neither CAS nor idempotency. Explicitly create a snapshot only.
// The attempt survives a lost reply. Never automatically resend ambiguous writes.
fn copy(c: &mut Connection, cloud: &Cloud, q: &Value) -> Result<Value> {
    let id = number(&q["id"])?;
    let profile = cloud.get("/user/profile")?;
    if number(&profile["id"])? != cloud.auth.user {
        return Err("身份发生变化".into());
    }
    let tx = c.transaction_with_behavior(Immediate)?;
    if !tx
        .prepare("SELECT 1 FROM cloud_state WHERE protocol=0")?
        .exists([])?
    {
        return Err("仅兼容模式支持另存云端副本".into());
    }
    let n = store::get(&tx, id)?;
    if n["rev"] != q["rev"] || n["fields"]["deleted"] == true || !n["remote"].is_null() {
        return Err("请先确认当前稿件".into());
    }
    let uid = string(&n["uid"])?;
    let rev = number(&n["rev"])?;
    let f = &n["fields"];
    let body = string(&f["content"])?;
    if body.contains(files::PREFIX) {
        return Err("本篇含本机图片，请先导出含图片 ZIP，等待资源同步开放".into());
    }
    if tx.execute(
        "INSERT OR IGNORE INTO copy_attempt(uid,rev) VALUES(?,?)",
        params![uid, rev],
    )? == 0
    {
        return Err("该版本已申请创建，请先到网页核对，避免重复".into());
    }
    let title: String = format!("副本 · {}", string(&f["title"])?)
        .chars()
        .take(100)
        .collect();
    let data = json!({"title":title,"content":body,"noteType":f["noteType"],"folderId":number(&f["folderId"])?,"tagNames":f["tagNames"]});
    tx.commit()?;
    let saved = cloud
        .send(cloud.request("POST", "/note")?.json(&data))
        .map_err(|e| {
            if e.to_string() == EXPIRED {
                EXPIRED
            } else {
                "创建结果未确认，请先在网页核对，原稿仍在本机"
            }
        })?;
    let server = number(&saved["id"])?;
    c.execute(
        "UPDATE copy_attempt SET server_id=? WHERE uid=? AND rev=?",
        params![server, uid, rev],
    )?;
    Ok(json!(server.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn old_server_edit_never_overwrites_draft() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let mut c = vault::open_workspace(dir.path(), false)?;
        let mut d = json!({"id":38,"content":"初稿","title":"测试","folderId":0,"top":false,"tags":[],"noteType":1});
        ingest(&mut c, &d, false, "a")?;
        let mut n = store::get(&c, 1)?;
        n["fields"]["content"] = json!("本机修改");
        store::save(&mut c, &n)?;
        d["content"] = json!("网页修改");
        ingest(&mut c, &d, false, "b")?;
        ingest(&mut c, &d, false, "c")?;
        let n = store::get(&c, 1)?;
        assert_eq!(n["remote"]["content"], "网页修改");
        assert_eq!(n["fields"]["content"], "本机修改");
        assert_eq!(n["base"]["content"], "初稿");
        assert_eq!(n["version"], 2);
        Ok(())
    }
}
