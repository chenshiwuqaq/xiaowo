use crate::*;

pub fn status(c: &Connection) -> Result<Value> {
    Ok(c.query_row("SELECT online,prefs,last_sync,(SELECT count(*) FROM outbox),(SELECT count(*) FROM conflicts),
      (SELECT count(*) FROM notes WHERE server_id IS NOT NULL),(SELECT count(*) FROM mock_notes),
      (SELECT coalesce(sum(length(bytes)),0) FROM assets),(SELECT coalesce(sum(xp),0) FROM mock_days),
      (SELECT count(*) FROM writing_events)+(SELECT coalesce(sum(count),0) FROM held_events),(SELECT count(*) FROM inbox),(SELECT count(*) FROM held_events) FROM workspace",[],|r|{
        Ok(json!({"online":r.get::<_,bool>(0)?,"prefs":parse(r.get(1)?)?,"last":r.get::<_,i64>(2)?,
            "pending":r.get::<_,i64>(3)?,"conflicts":r.get::<_,i64>(4)?,"downloaded":r.get::<_,i64>(5)?,
            "total":r.get::<_,i64>(6)?,"bytes":r.get::<_,i64>(7)?,"xp":r.get::<_,i64>(8)?,
            "events":r.get::<_,i64>(9)?,"inbox":r.get::<_,i64>(10)?,"held":r.get::<_,i64>(11)?}))
    })?)
}

pub fn inventory(c: &Connection) -> Result<Value> {
    let mut stmt = c.prepare(
        "SELECT id,uid,rev,title,kind,copies FROM sync_info
        WHERE queued OR copies IS NOT NULL OR kind='missing' ORDER BY id",
    )?;
    let rows=stmt.query_map([], |r|Ok(json!({
        "id":r.get::<_,i64>(0)?, "uid":r.get::<_,String>(1)?, "rev":r.get::<_,i64>(2)?,
        "title":r.get::<_,String>(3)?, "kind":r.get::<_,String>(4)?, "copies":r.get::<_,Option<String>>(5)?
    })))?.collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(json!(rows))
}

pub fn consent(c: &mut Connection, q: &Value) -> Result<()> {
    let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let enabled = q["enabled"].as_bool().ok_or("缺少上传选择")?;
    if enabled {
        cloud::online(&tx)?;
        if !tx.prepare("SELECT 1 FROM cloud_state WHERE protocol=1 AND writable AND complete AND scan_max IS NULL")?.exists([])?
            || inventory(&tx)?!=q["reviewed"] {
            return Err("待同步清单或服务状态已变化，请重新核对".into());
        }
    }
    tx.execute(
        "UPDATE workspace SET prefs=json_set(prefs,'$.upload',json(?))",
        [enabled.to_string()],
    )?;
    tx.commit()?;
    Ok(())
}

fn sync_info(c: &Connection, id: i64) -> rusqlite::Result<Value> {
    c.query_row("SELECT kind,copies FROM sync_info WHERE id=?", [id], |r| {
        Ok(json!({
            "kind":r.get::<_,String>(0)?, "copies":r.get::<_,Option<String>>(1)?
        }))
    })
}

pub fn list(c: &Connection, q: &Value) -> Result<Value> {
    let term = q["term"].as_str().unwrap_or("").trim();
    // 短词直接扫描 FTS 保存的原文，避免为每篇候选反复解码整份 JSON。
    let filter = if term.is_empty() {
        "?1=''"
    } else if term.chars().count() >= 3 {
        "n.id IN (SELECT rowid FROM notes_fts WHERE notes_fts MATCH ?1)"
    } else if term.bytes().any(|c| c.is_ascii_alphabetic()) {
        "n.id IN (SELECT rowid FROM notes_fts WHERE instr(lower(title),lower(?1)) OR instr(lower(content),lower(?1)))"
    } else {
        "n.id IN (SELECT rowid FROM notes_fts WHERE instr(title,?1) OR instr(content,?1))"
    };
    let query = if term.chars().count() >= 3 {
        format!("\"{}\"", term.replace('"', "\"\""))
    } else {
        term.into()
    };
    let priority = if term.is_empty() {
        ""
    } else {
        "(instr(lower(n.title),lower(?5))>0) DESC,"
    };
    let mut stmt=c.prepare(&format!("SELECT n.id,n.title,substr(n.content,1,95),n.modified,n.rev,
      json_extract(n.fields,'$.top'),o.uid IS NOT NULL,k.uid IS NOT NULL,n.uid
      FROM notes n LEFT JOIN outbox o ON n.uid=o.uid LEFT JOIN conflicts k ON n.uid=k.uid
      WHERE {filter} AND CASE ?2 WHEN 'trash' THEN json_extract(n.fields,'$.deleted')=1
      WHEN 'pending' THEN (o.uid IS NOT NULL OR n.id IN (SELECT id FROM sync_info WHERE kind='missing')) WHEN 'conflict' THEN k.uid IS NOT NULL ELSE json_extract(n.fields,'$.deleted')=0 END
      AND (?3='' OR json_extract(n.fields,'$.folderId')=?3)
      AND (?4='' OR EXISTS(SELECT 1 FROM json_each(n.fields,'$.tagNames') WHERE value=?4))
      AND (?7='' OR n.id IN (SELECT id FROM sync_info WHERE kind=?7)) ORDER BY {priority}6 DESC,n.modified DESC,n.id DESC LIMIT 51 OFFSET ?6"))?;
    let rows=stmt.query_map(params![query,q["scope"].as_str(),q["folder"].as_str().unwrap_or(""),
        q["tag"].as_str().unwrap_or(""),term,q["offset"].as_i64().unwrap_or(0),q["kind"].as_str().unwrap_or("")],|r|Ok(json!({
        "sync":sync_info(c,r.get(0)?)?,"id":r.get::<_,i64>(0)?,"title":r.get::<_,String>(1)?,"summary":r.get::<_,String>(2)?,"uid":r.get::<_,String>(8)?,"modified":r.get::<_,i64>(3)?,
        "rev":r.get::<_,i64>(4)?,"top":r.get::<_,bool>(5)?,"pending":r.get::<_,bool>(6)?,"conflict":r.get::<_,bool>(7)?
    })))?.collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(json!(rows))
}

pub fn get(c: &Connection, id: i64) -> Result<Value> {
    Ok(c.query_row("SELECT n.uid,n.fields,n.rev,n.cloud,n.base,k.remote,k.choices,k.version,n.server_id,k.draft
        FROM notes n LEFT JOIN conflicts k ON n.uid=k.uid WHERE n.id=?", [id],|r|{
        let optional=|i|parse(r.get::<_,Option<String>>(i)?.unwrap_or("null".into()));
        Ok(json!({"sync":sync_info(c,id)?,"id":id,"uid":r.get::<_,String>(0)?,"fields":parse(r.get(1)?)?,"rev":r.get::<_,i64>(2)?,
            "cloud":r.get::<_,i64>(3)?,"base":optional(4)?,"remote":optional(5)?,"choices":optional(6)?,
            "version":r.get::<_,Option<i64>>(7)?,"serverId":r.get::<_,Option<i64>>(8)?,"draft":r.get::<_,Option<String>>(9)?}))
    })?)
}

pub fn save(c: &mut Connection, q: &Value) -> Result<Value> {
    let mut f: Fields = serde_json::from_value(q["fields"].clone())?;
    f.content = assets::known_links(c, &f.content)?;
    if f.title.encode_utf16().count() > 200 || f.content.len() > 16 * 1024 * 1024 {
        return Err("标题或正文超出限制".into());
    }
    let raw = serde_json::to_string(&f)?;
    let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let (id, uid, rev, prior) = if let Some(id) = q["id"].as_i64() {
        let old = get(&tx, id)?;
        // An open editor can still hold the former UID when bootstrap remaps its row.
        let migrated = tx
            .prepare("SELECT 1 FROM migrated_uid WHERE old=? AND uid=?")?
            .exists(params![q["uid"].as_str(), old["uid"].as_str()])?;
        if !migrated && !q["uid"].is_null() && old["uid"] != q["uid"] {
            return Err("笔记标识已变更，请先另存当前稿".into());
        }
        let mut prior = old["fields"]["content"].as_str().unwrap_or("").to_owned();
        if old["rev"] != q["rev"] {
            // The server advanced while the editor was still composing. Keep the old
            // base and both versions until the user or the merge worker resolves it.
            if q["race"] != true
                || (!migrated && q["uid"] != old["uid"])
                || old["fields"] != old["base"]
                || old["remote"] != Value::Null
                || q["base"].is_null()
                || (!migrated && https::number(&q["cloud"])? >= https::number(&old["cloud"])?)
                || tx
                    .prepare("SELECT 1 FROM outbox WHERE uid=?")?
                    .exists([https::string(&old["uid"])?])?
            {
                return Err("版本已更新，请先另存当前稿".into());
            }
            let base: Fields = serde_json::from_value(q["base"].clone())?;
            prior = base.content;
            tx.execute("INSERT INTO conflicts(uid,remote,version) SELECT uid,fields,cloud FROM notes WHERE id=?",[id])?;
            tx.execute(
                "UPDATE notes SET base=?,cloud=? WHERE id=?",
                params![
                    q["base"].to_string(),
                    if migrated {
                        0
                    } else {
                        https::number(&q["cloud"])?
                    },
                    id
                ],
            )?;
        }
        if old["remote"] != Value::Null
            && !(q["race"] == true
                && (migrated || q["uid"] == old["uid"])
                && old["choices"] == json!([])
                && old["draft"].is_null())
        {
            return Err("请先处理冲突".into());
        }
        if old["fields"] == serde_json::to_value(&f)? {
            return Ok(old);
        }
        tx.execute(
            "UPDATE notes SET fields=?,rev=rev+1,modified=? WHERE id=?",
            params![raw, now(), id],
        )?;
        (
            id,
            old["uid"].as_str().unwrap().to_string(),
            old["rev"].as_i64().unwrap() + 1,
            prior,
        )
    } else {
        let uid = uuid();
        tx.execute(
            "INSERT INTO notes(uid,fields,rev,cloud,modified) VALUES(?,?,1,0,?)",
            params![uid, raw, now()],
        )?;
        (tx.last_insert_rowid(), uid, 1, String::new())
    };
    tx.execute("INSERT OR IGNORE INTO outbox(uid) VALUES(?)", [&uid])?;
    tx.execute("DELETE FROM sync_issue WHERE uid=?", [&uid])?;
    if prior != f.content {
        let source = if rev == 1 && q["import"] == true {
            "import"
        } else if q["source"] == "ai" {
            "ai"
        } else {
            "edit"
        };
        let day: String = tx.query_row("SELECT date('now','+8 hours')", [], |r| r.get(0))?;
        // 同日未发送的连续输入压缩为一条。冻结中的内容永远不能被后续编辑改写。
        let changed=tx.execute("UPDATE writing_events SET rev=?1,after=?2 WHERE uid=?3 AND day=?4 AND source=?5
           AND after=?6 AND rev>coalesce((SELECT version FROM outbox WHERE uid=?3),0) AND rev=(SELECT max(rev) FROM writing_events WHERE uid=?3)",
           params![rev,f.content,uid,day,source,prior])?;
        if changed == 0 {
            tx.execute(
                "INSERT INTO writing_events VALUES(?,?,?,?,?,?,?)",
                params![uuid(), uid, rev, day, source, prior, f.content],
            )?;
        }
    }
    let result = get(&tx, id)?;
    tx.commit()?;
    Ok(result)
}

pub fn resolve(c: &mut Connection, q: &Value) -> Result<Value> {
    let tx = c.transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)?;
    let id = q["id"].as_i64().ok_or("缺少笔记")?;
    let old = get(&tx, id)?;
    if (!q["uid"].is_null() && old["uid"] != q["uid"])
        || old["rev"] != q["rev"]
        || old["version"] != q["version"]
        || old["remote"].is_null()
    {
        return Err("版本变化，请重新比较".into());
    }
    let uid = old["uid"].as_str().unwrap();
    if !q["choices"].is_null() {
        tx.execute(
            "UPDATE conflicts SET choices=?,draft=? WHERE uid=?",
            params![q["choices"].to_string(), q["draft"].as_str(), uid],
        )?;
    } else {
        let f: Fields = serde_json::from_value(q["fields"].clone())?;
        if f.title.encode_utf16().count() > 200 || f.content.len() > 16 * 1024 * 1024 {
            return Err("合并后标题或正文超出限制".into());
        }
        let fields = serde_json::to_string(&f)?;
        tx.execute(
            "INSERT INTO recovery SELECT uid,fields,base,?,? FROM notes WHERE uid=?",
            params![old["remote"].to_string(), now(), uid],
        )?;
        tx.execute(
            "UPDATE notes SET fields=?,base=?,cloud=?,rev=rev+1,modified=? WHERE id=?",
            params![
                fields,
                old["remote"].to_string(),
                old["version"].as_i64(),
                now(),
                id
            ],
        )?;
        tx.execute("DELETE FROM conflicts WHERE uid=?", [uid])?;
        if old["remote"] == q["fields"] {
            tx.execute("DELETE FROM outbox WHERE uid=?", [uid])?;
            tx.execute("DELETE FROM writing_events WHERE uid=?", [uid])?;
        }
    }
    let result = get(&tx, id)?;
    tx.commit()?;
    Ok(result)
}

// A batch is a series of independent CAS writes, never a blind overwrite.
pub fn organize(c: &mut Connection, q: &Value) -> Result<Value> {
    let id = https::number(&q["id"])?;
    let mut n = get(c, id)?;
    if n["uid"] != q["uid"]
        || n["rev"] != q["rev"]
        || n["fields"]["deleted"] == true
        || !n["remote"].is_null()
    {
        return Err("版本变化、冲突或已回收，请先查看".into());
    }
    match q["action"].as_str() {
        Some("move") => n["fields"]["folderId"] = json!(https::number(&q["folder"])?.to_string()),
        Some("trash") => n["fields"]["deleted"] = json!(true),
        _ => return Err("请选择整理操作".into()),
    }
    save(c, &n)?;
    Ok(Value::Null)
}

pub fn home(c: &Connection) -> Result<Value> {
    let cards = |pinned: bool| -> Result<Value> {
        let mut stmt = c.prepare(
            "SELECT id,uid,title,modified FROM notes WHERE json_extract(fields,'$.deleted')=0
            AND (NOT ? OR json_extract(fields,'$.top')=1) ORDER BY modified DESC,id DESC LIMIT 6",
        )?;
        let rows = stmt
            .query_map([pinned], |r| {
                Ok(json!({"id":r.get::<_,i64>(0)?,"uid":r.get::<_,String>(1)?,
            "title":r.get::<_,String>(2)?,"modified":r.get::<_,i64>(3)?}))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(json!(rows))
    };
    let stats = c
        .query_row("SELECT stats FROM home_cache", [], |r| parse(r.get(0)?))
        .optional()?;
    let mut stmt = c.prepare("SELECT prior,after FROM writing_events WHERE source='edit'")?;
    let mut edits = stmt.query([])?;
    let mut estimate = 0;
    while let Some(r) = edits.next()? {
        estimate += (simulation::count(&r.get::<_, String>(1)?)
            - simulation::count(&r.get::<_, String>(0)?))
        .max(0);
    }
    Ok(json!({"recent":cards(false)?,"pinned":cards(true)?,"stats":stats,"estimate":estimate}))
}
