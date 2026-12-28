//! v1 transport. Outbound packets are immutable until a matching receipt arrives.
use crate::*;
use https::{items, number, string, Cloud};
use rusqlite::TransactionBehavior::Immediate;
#[cfg(test)]
#[path = "protocol_tests.rs"]
mod tests;

fn uid(v: &Value) -> Result<String> {
    Ok(uuid::Uuid::parse_str(string(v)?)?.to_string())
}
fn receive(tx: &Connection, snapshot: &Value) -> Result<()> {
    let key = uid(&snapshot["noteUid"])?;
    let server = number(&snapshot["serverId"])?;
    let rev = number(&snapshot["revision"])?;
    if rev == 0 || server == 0 {
        return Err("远端版本无效".into());
    }
    let _: Fields = serde_json::from_value(snapshot["fields"].clone())?;
    let raw = snapshot["fields"].to_string();
    if tx
        .prepare("SELECT 1 FROM notes WHERE uid=? AND (server_id IS NULL OR server_id<>?)")?
        .exists(params![key, server])?
    {
        // A lost CREATE receipt may have a server id before this replica does.
        if !tx
            .prepare("SELECT 1 FROM outbox WHERE uid=? AND op IS NOT NULL AND expected=0")?
            .exists([&key])?
        {
            return Err("远端笔记身份不一致".into());
        }
    }
    // Match legacy rows by server ID exactly once, not by title or timestamps.
    if tx
        .prepare("SELECT 1 FROM legacy_seen WHERE server_id=?")?
        .exists([server])?
    {
        tx.execute_batch("PRAGMA defer_foreign_keys=ON;")?;
        let old: String =
            tx.query_row("SELECT uid FROM notes WHERE server_id=?", [server], |r| {
                r.get(0)
            })?;
        tx.execute(
            "UPDATE notes SET uid=?,cloud=0 WHERE server_id=?",
            params![key, server],
        )?;
        if old != key {
            tx.execute("INSERT INTO migrated_uid VALUES(?,?)", params![old, key])?;
        }
        for table in [
            "outbox",
            "conflicts",
            "writing_events",
            "copy_attempt",
            "recovery",
            "sync_issue",
            "held_events",
        ] {
            tx.execute(
                &format!("UPDATE {table} SET uid=? WHERE uid=?"),
                params![key, old],
            )?;
        }
        tx.execute("DELETE FROM legacy_missing WHERE server_id=?", [server])?;
        // Re-establish the revision without discarding the user's draft or choices
        // when the v1 snapshot is identical to the last legacy comparison.
        let previous:Value=tx.query_row("SELECT coalesce(k.remote,n.base,'null') FROM notes n LEFT JOIN conflicts k USING(uid) WHERE n.uid=?",[&key],|r|parse(r.get(0)?))?;
        if previous == snapshot["fields"] {
            if tx.execute(
                "UPDATE conflicts SET version=? WHERE uid=?",
                params![rev, key],
            )? == 0
            {
                tx.execute("UPDATE notes SET cloud=? WHERE uid=?", params![rev, key])?;
            }
            tx.execute("DELETE FROM legacy_seen WHERE server_id=?", [server])?;
            return Ok(());
        }
        tx.execute("UPDATE conflicts SET version=0 WHERE uid=?", [&key])?;
        tx.execute("DELETE FROM legacy_seen WHERE server_id=?", [server])?;
    }
    tx.execute(
        "INSERT INTO inbox(uid,version,fields,server_id) VALUES(?,?,?,?)",
        params![key, rev, raw, server],
    )?;
    Ok(())
}
fn deleted(tx: &Connection, key: &str) -> Result<()> {
    // Never recreate a remote tombstone. Keep unsubmitted text only in manual recovery.
    tx.execute("INSERT INTO recovery SELECT uid,fields,base,NULL,? FROM notes WHERE uid=? AND uid IN(SELECT uid FROM outbox)",params![now(),key])?;
    tx.execute("INSERT INTO recovery SELECT n.uid,json_set(n.fields,'$.content',k.draft),n.base,NULL,? FROM notes n JOIN conflicts k USING(uid) WHERE n.uid=? AND k.draft IS NOT NULL",params![now(),key])?;
    tx.execute(
        "DELETE FROM packets WHERE op IN(SELECT op FROM outbox WHERE uid=?)",
        [key],
    )?;
    for table in [
        "inbox",
        "sync_issue",
        "confirmed",
        "conflicts",
        "writing_events",
        "outbox",
        "notes",
    ] {
        tx.execute(&format!("DELETE FROM {table} WHERE uid=?"), [key])?;
    }
    Ok(())
}
fn fetch(c: &mut Connection, api: &Cloud, key: &str, seq: Option<i64>) -> Result<()> {
    cloud::online(c)?;
    let item = api.get(&format!("/sync/v1/notes/{key}"))?;
    let tx = c.transaction_with_behavior(Immediate)?;
    if item["status"] == "DELETED" {
        deleted(&tx, key)?
    } else {
        if item["noteUid"] != key {
            return Err("远端稿件标识不一致".into());
        }
        receive(&tx, &item)?;
    }
    if let Some(pos) = seq {
        tx.execute("UPDATE workspace SET cursor=?", [pos])?;
    }
    tx.commit()?;
    while simulation::consume(c)? {}
    Ok(())
}
pub fn verify_write(c: &Connection, api: &Cloud) -> Result<()> {
    cloud::online(c)?;
    if !may_upload(c)? {
        return Err("请先核对清单并允许本账号上传".into());
    }
    let boot = api.probe()?;
    if boot["protocol"] != 1
        || boot["writable"] != true
        || number(&boot["userId"])? != api.auth.user
    {
        return Err("服务未开放写入，请重新同步".into());
    }
    Ok(())
}

pub fn history_action(c: &mut Connection, api: &Cloud, op: &str, q: &Value) -> Result<Value> {
    let id = number(&q["id"])?;
    let note = store::get(c, id)?;
    let key = uid(&note["uid"])?;
    if note["uid"] != q["uid"]
        || note["rev"] != q["rev"]
        || note["cloud"] != q["cloud"]
        || note["serverId"].is_null()
    {
        return Err("本机笔记已变化，请重新打开".into());
    }
    let path = format!("/sync/v1/notes/{key}");
    if op == "historyPreview" {
        return api.get(&format!("{path}/history/{}", number(&q["historyId"])?));
    }
    verify_write(c, api)?;
    if !matches!(
        note["sync"]["kind"].as_str(),
        Some("confirmed" | "downloaded")
    ) || (note["fields"]["deleted"] == true) != (op == "erase")
    {
        return Err("请先完成当前笔记的同步与核对".into());
    }
    let rev = number(&note["cloud"])?;
    let request = match op {
        "erase" => api.request("DELETE", &format!("{path}?baseRev={rev}"))?,
        "restoreHistory" => api.request(
            "PUT",
            &format!("{path}/history/{}?baseRev={rev}", number(&q["historyId"])?),
        )?,
        _ => return Err("操作无效".into()),
    };
    if op == "restoreHistory" {
        c.execute(
            "INSERT INTO recovery SELECT uid,fields,base,NULL,? FROM notes WHERE uid=? AND rev=?",
            params![now(), key, number(&note["rev"])?],
        )?;
    }
    cloud::online(c)?;
    api.send(request)?;
    fetch(c, api, &key, None)?;
    Ok(Value::Null)
}

fn begin(c: &mut Connection, boot: &Value) -> Result<()> {
    let tx = c.transaction_with_behavior(Immediate)?;
    tx.execute("DELETE FROM scan_seen", [])?;
    tx.execute(
        "UPDATE cloud_state SET scan_max=?,after_id=0,complete=0",
        [number(&boot["maxId"])?],
    )?;
    tx.execute("UPDATE workspace SET cursor=?", [number(&boot["cursor"])?])?;
    tx.commit()?;
    Ok(())
}
fn accept_page(c: &mut Connection, page: &Value, after: i64, max: i64) -> Result<bool> {
    let next = number(&page["afterId"])?;
    let more = page["hasMore"].as_bool().ok_or("分页状态缺失")?;
    if next > max || (more && next <= after) {
        return Err("下载进度无效".into());
    }
    let tx = c.transaction_with_behavior(Immediate)?;
    let mut last = after;
    for item in items(&page["items"])? {
        let id = number(&item["serverId"])?;
        if id <= last || id > max {
            return Err("分页顺序异常".into());
        }
        last = id;
        receive(&tx, item)?;
        tx.execute(
            "INSERT OR IGNORE INTO scan_seen VALUES(?)",
            [uid(&item["noteUid"])?],
        )?;
    }
    if next != last
        || tx.execute(
            "UPDATE cloud_state SET after_id=? WHERE after_id=? AND scan_max=?",
            params![next, after, max],
        )? != 1
    {
        return Err("分页游标不匹配".into());
    }
    tx.commit()?;
    Ok(more)
}
fn scan(c: &mut Connection, api: &Cloud) -> Result<()> {
    loop {
        cloud::online(c)?;
        let (after, max): (i64, Option<i64>) =
            c.query_row("SELECT after_id,scan_max FROM cloud_state", [], |r| {
                Ok((r.get(0)?, r.get(1)?))
            })?;
        let Some(max) = max else { return Ok(()) };
        let page = api.get(&format!(
            "/sync/v1/notes?afterId={after}&maxId={max}&limit=40&includeTrash=true"
        ))?;
        let more = accept_page(c, &page, after, max)?;
        while simulation::consume(c)? {}
        if more {
            continue;
        }
        let missing=c.prepare("SELECT uid FROM notes WHERE server_id IS NOT NULL AND uid NOT IN(SELECT uid FROM scan_seen) AND server_id NOT IN(SELECT server_id FROM legacy_seen)")?.query_map([],|r|r.get::<_,String>(0))?.collect::<rusqlite::Result<Vec<_>>>()?;
        for key in missing {
            fetch(c, api, &key, None)?;
        }
        c.execute("UPDATE cloud_state SET scan_max=NULL", [])?;
        return Ok(());
    }
}
fn pull(c: &mut Connection, api: &Cloud) -> Result<()> {
    let mut reset = false;
    loop {
        cloud::online(c)?;
        let mut cursor: i64 = c.query_row("SELECT cursor FROM workspace", [], |r| r.get(0))?;
        let page = api.get(&format!("/sync/v1/changes?after={cursor}&limit=100"))?;
        if page["status"] == "RESET_REQUIRED" {
            if reset {
                return Err("服务端要求重新下载，请稍后再试".into());
            }
            let fresh = api.probe()?;
            if number(&fresh["userId"])? != api.auth.user {
                return Err("账号不匹配".into());
            }
            if fresh["protocol"] != 1 {
                return Err("协议已变化".into());
            }
            catalog(c, &fresh)?;
            reset = true;
            begin(c, &fresh)?;
            scan(c, api)?;
            continue;
        }
        let rows = items(&page["items"])?;
        for event in rows {
            let pos = number(&event["seq"])?;
            if pos != cursor + 1 {
                return Err("事件序列不连续".into());
            }
            if event["noteUid"] == "" {
                let fresh = api.probe()?;
                if number(&fresh["userId"])? != api.auth.user {
                    return Err("身份不一致".into());
                }
                let tx = c.transaction_with_behavior(Immediate)?;
                catalog(&tx, &fresh)?;
                tx.execute("UPDATE workspace SET cursor=?", [pos])?;
                tx.commit()?;
            } else {
                let key = uid(&event["noteUid"])?;
                fetch(c, api, &key, Some(pos))?;
            }
            cursor = pos;
        }
        if number(&page["nextCursor"])? != cursor {
            return Err("同步进度异常".into());
        }
        if page["hasMore"] == false {
            return Ok(());
        }
        if rows.is_empty() {
            return Err("缺少后续事件".into());
        }
    }
}
fn packet(c: &mut Connection, api: &Cloud, key: &str) -> Result<Option<Value>> {
    if let Some(body) = c
        .query_row(
            "SELECT body FROM packets JOIN outbox USING(op) WHERE uid=?",
            [key],
            |r| parse(r.get(0)?),
        )
        .optional()?
    {
        return Ok(Some(body));
    }
    let (raw,rev,base,was_deleted,device):(String,i64,i64,bool,String)=c.query_row("SELECT fields,rev,cloud,coalesce(json_extract(base,'$.deleted'),0),device FROM notes,workspace WHERE uid=?",[key],|r|Ok((r.get(0)?,r.get(1)?,r.get(2)?,r.get(3)?,r.get(4)?)))?;
    let mut fields: Value = serde_json::from_str(&raw)?;
    let kind = if base == 0 {
        "CREATE"
    } else if fields["deleted"] == true {
        "TRASH"
    } else if was_deleted {
        "RESTORE"
    } else {
        "UPDATE"
    };
    fields["content"] = json!(assets::canonical(c, api, string(&fields["content"])?)?);
    let mut events=c.prepare("SELECT id,day,source,prior,after FROM writing_events WHERE uid=? AND rev<=? ORDER BY rev")?.query_map(params![key,rev],|r|Ok(json!({"eventId":r.get::<_,String>(0)?,"day":r.get::<_,String>(1)?,"source":r.get::<_,String>(2)?,"before":r.get::<_,String>(3)?,"after":r.get::<_,String>(4)?})))?.collect::<rusqlite::Result<Vec<_>>>()?;
    for event in &mut events {
        for k in ["before", "after"] {
            event[k] = json!(assets::canonical(c, api, string(&event[k])?)?)
        }
    }
    let op = uuid();
    let data = json!({"deviceId":device,"operations":[{"opId":op,"noteUid":key,"localRev":rev.to_string(),"kind":kind,"baseRev":base.to_string(),"fields":fields,"events":events}]});
    let tx = c.transaction_with_behavior(Immediate)?;
    if tx.execute("UPDATE outbox SET op=?1,frozen=?2,version=?3,expected=?4 WHERE uid=?5 AND op IS NULL AND EXISTS(SELECT 1 FROM notes WHERE uid=?5 AND rev=?3 AND cloud=?4)",params![op,raw,rev,base,key])?==0{return Ok(None)}
    tx.execute(
        "INSERT INTO packets VALUES(?,?)",
        params![op, data.to_string()],
    )?;
    tx.commit()?;
    Ok(Some(data))
}
fn ack(c: &mut Connection, key: &str, data: &Value, reply: &Value) -> Result<()> {
    let sent = &data["operations"][0];
    let op = uid(&sent["opId"])?;
    let rev = number(&sent["localRev"])?;
    let server = number(&reply["serverId"])?;
    let cloud = number(&reply["revision"])?;
    if reply["opId"] != op || sent["noteUid"] != key || cloud <= number(&sent["baseRev"])? {
        return Err("回执不匹配".into());
    }
    let tx = c.transaction_with_behavior(Immediate)?;
    if server==0 || !tx.prepare("SELECT 1 FROM outbox o JOIN notes n USING(uid) JOIN packets p USING(op)
        WHERE o.uid=? AND o.op=? AND o.version=? AND o.expected=n.cloud AND (n.server_id IS NULL OR n.server_id=?) AND p.body=?")?
        .exists(params![key,op,rev,server,data.to_string()])? {
        return Err("回执与在途版本不一致".into());
    }
    let base = sent["fields"].to_string();
    let (current, mut fields): (i64, Value) =
        tx.query_row("SELECT rev,fields FROM notes WHERE uid=?", [key], |r| {
            Ok((r.get(0)?, parse(r.get(1)?)?))
        })?;
    let raw = if current == rev {
        base.clone()
    } else {
        fields["content"] = json!(assets::known_links(&tx, string(&fields["content"])?)?);
        fields.to_string()
    };
    tx.execute(
        "UPDATE notes SET base=?,fields=?,cloud=?,server_id=? WHERE uid=?",
        params![base, raw, cloud, server, key],
    )?;
    tx.execute(
        "INSERT OR REPLACE INTO confirmed VALUES(?,?)",
        params![key, rev],
    )?;
    tx.execute("DELETE FROM sync_issue WHERE uid=?", [key])?;
    let count = items(&sent["events"])?.len();
    if count > 0 && reply["settlement"] != "CONFIRMED" {
        tx.execute(
            "INSERT INTO held_events VALUES(?,?,?,?)",
            params![op, key, data.to_string(), count],
        )?;
    }
    tx.execute(
        "DELETE FROM writing_events WHERE uid=? AND rev<=?",
        params![key, rev],
    )?;
    tx.execute(
        "DELETE FROM outbox WHERE op=? AND version=(SELECT rev FROM notes WHERE uid=?)",
        params![op, key],
    )?;
    tx.execute(
        "UPDATE outbox SET op=NULL,frozen=NULL,version=NULL,expected=NULL WHERE op=?",
        [&op],
    )?;
    tx.execute("DELETE FROM packets WHERE op=?", [op])?;
    tx.commit()?;
    Ok(())
}
fn confirm_events(c: &Connection, op: &str, reply: &Value) -> Result<usize> {
    if reply["opId"] != op || reply["status"] != "DUPLICATE" {
        return Err("核算回执不匹配".into());
    }
    if reply["settlement"] != "CONFIRMED" {
        return Ok(0);
    }
    Ok(c.execute("DELETE FROM held_events WHERE op=?", [op])?)
}

pub fn retry_settlement(c: &Connection, api: &Cloud) -> Result<Value> {
    verify_write(c, api)?;
    let rows = c
        .prepare("SELECT op,body FROM held_events ORDER BY rowid")?
        .query_map([], |r| Ok((r.get::<_, String>(0)?, parse(r.get(1)?)?)))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    let mut count = 0;
    for (op, body) in rows {
        if !may_upload(c)? {
            return Err("请先开启本账号上传".into());
        }
        let reply = api.send(
            api.request("POST", "/sync/v1/settle")?
                .json(&body["operations"][0]),
        )?;
        count += confirm_events(c, &op, &reply)?;
    }
    Ok(json!(count))
}

pub fn may_upload(c: &Connection) -> Result<bool> {
    Ok(c.query_row("SELECT online=1 AND expired=0 AND protocol=1 AND writable=1 AND coalesce(json_extract(prefs,'$.upload'),0)=1 FROM cloud_state,workspace",[],|r|r.get(0))?)
}
fn push(c: &mut Connection, api: &Cloud, retry: bool, target: Option<i64>) -> Result<()> {
    let keys=c.prepare("SELECT o.uid FROM outbox o JOIN notes n USING(uid) WHERE (o.op IS NOT NULL)=?1 AND (?2 IS NULL OR n.id=?2) AND o.uid NOT IN(SELECT uid FROM conflicts) AND (n.server_id IS NULL OR n.server_id NOT IN(SELECT server_id FROM legacy_seen))")?.query_map(params![retry,target],|r|r.get::<_,String>(0))?.collect::<rusqlite::Result<Vec<_>>>()?;
    for key in keys {
        cloud::online(c)?;
        if !may_upload(c)? {
            return Err("上传已暂停".into());
        }
        let data = match packet(c, api, &key) {
            Ok(Some(value)) => value,
            Ok(None) => continue,
            Err(e) if e.to_string() != https::EXPIRED && !e.is::<rusqlite::Error>() => {
                cloud::online(c)?;
                c.execute(
                    "INSERT OR REPLACE INTO sync_issue VALUES(?,'asset')",
                    [&key],
                )?;
                continue;
            }
            Err(e) => return Err(e),
        };
        cloud::online(c)?;
        if !may_upload(c)? {
            return Err("上传已暂停".into());
        }
        let replies = api.send(api.request("POST", "/sync/v1/push")?.json(&data))?;
        let reply = &replies[0];
        let op = uid(&data["operations"][0]["opId"])?;
        if reply["opId"] != op {
            return Err("云端回执不匹配".into());
        }
        match string(&reply["status"])? {
            "APPLIED" | "DUPLICATE" => ack(c, &key, &data, reply)?,
            "CONFLICT" | "DELETED" | "INVALID" => {
                let tx = c.transaction_with_behavior(Immediate)?;
                tx.execute("DELETE FROM packets WHERE op=?", [&op])?;
                tx.execute(
                    "UPDATE outbox SET op=NULL,frozen=NULL,version=NULL,expected=NULL WHERE op=?",
                    [op],
                )?;
                if reply["status"] == "INVALID" {
                    tx.execute(
                        "INSERT OR REPLACE INTO sync_issue VALUES(?,'invalid')",
                        [&key],
                    )?;
                }
                tx.commit()?;
                if reply["status"] != "INVALID" {
                    fetch(c, api, &key, None)?;
                }
            }
            _ => return Err("尚未收到确认，将按原请求重试".into()),
        }
    }
    Ok(())
}
fn catalog(c: &Connection, boot: &Value) -> Result<()> {
    c.execute(
        "UPDATE cloud_state SET protocol=1,writable=?,catalog=?,total=?",
        params![
            boot["writable"] == true,
            json!({"folders":boot["folders"],"types":boot["types"],"tags":boot["tags"]})
                .to_string(),
            number(&boot["total"])?
        ],
    )?;
    Ok(())
}
pub fn sync(c: &mut Connection, api: &Cloud, boot: &Value, target: Option<i64>) -> Result<()> {
    let prev: i64 = c.query_row("SELECT protocol FROM cloud_state", [], |r| r.get(0))?;
    if prev != 1 {
        begin(c, boot)?;
    }
    catalog(c, boot)?;
    let writable = may_upload(c)?;
    if writable {
        push(c, api, true, target)?;
        while simulation::consume(c)? {}
    }
    scan(c, api)?;
    pull(c, api)?;
    if writable && may_upload(c)? {
        push(c, api, false, target)?;
        pull(c, api)?;
    }
    Ok(())
}
