//! 单机内测使用独立的模拟端表。注入故障时可以在提交和确认之间关闭进程。
use crate::*;
use regex::Regex;
use std::sync::LazyLock;

pub fn seed(c: &Connection) -> Result<()> {
    for (title,content,folder) in [
        ("春日实验记录","室温 20 ℃，湿度 40%。\n\n## 观察记录\n\n窗边的薄荷长出了第一对新叶。\n\n样本共 20 份。\n","1"),
        ("留给明天的一页","慢慢写，想到什么就记什么。\n\n- [ ] 整理今天的实验照片\n- [ ] 带一本书上车\n\nAI 助手 · 离线写作测试 🌿 100%\n","2")
    ]{
        let f=json!({"title":title,"content":content,"folderId":folder,"noteType":if folder=="1"{1}else{2},
          "tagNames":[if folder=="1"{"实验"}else{"随笔"}],"top":false,"deleted":false});
        remote(c,&uuid(),&f.to_string(),0)?;
    }
    Ok(())
}

fn remote(c: &Connection, uid: &str, raw: &str, base: i64) -> Result<()> {
    let changed = if base == 0 {
        c.execute(
            "INSERT OR IGNORE INTO mock_notes(uid,fields,version) VALUES(?,?,1)",
            params![uid, raw],
        )?
    } else {
        c.execute(
            "UPDATE mock_notes SET fields=?,version=version+1 WHERE uid=? AND version=?",
            params![raw, uid, base],
        )?
    };
    if changed != 1 {
        return Err("远端版本已变更".into());
    }
    c.execute("INSERT INTO mock_changes(uid) VALUES(?)", [uid])?;
    Ok(())
}
pub fn change(c: &mut Connection, q: &Value) -> Result<Value> {
    let tx = c.transaction()?;
    let id = q["id"].as_i64().ok_or("未选择")?;
    let (uid, rev, raw): (String, i64, String) = tx.query_row(
        "SELECT uid,version,fields FROM mock_notes WHERE uid=(SELECT uid FROM notes WHERE id=?)",
        [id],
        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
    )?;
    let mut f: Fields = serde_json::from_str(&raw)?;
    if let Some(content) = q["content"].as_str() {
        if Some(rev) != q["version"].as_i64() {
            return Err("模拟网页版本过期，请重新打开".into());
        }
        f.content = content.into();
        remote(&tx, &uid, &serde_json::to_string(&f)?, rev)?;
        tx.commit()?;
    }
    Ok(json!({"content":f.content,"version":rev}))
}

pub fn count(text: &str) -> i64 {
    static SKIP: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
            r"(?s)\x60{3}.*?\x60{3}|!\[[^\]]*\]\([^)]+\)|\$\$.*?\$\$|\$[^$\n]{0,200}\$|\]\([^)]+\)",
        )
        .unwrap()
    });
    static WORD: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"[㐀-䶿一-鿿぀-ヿ가-힯]|[A-Za-z0-9À-ſ]+").unwrap());
    WORD.find_iter(&SKIP.replace_all(text, " ")).count() as i64
}
fn settle(tx: &Connection, uid: &str, version: i64, raw: &str) -> Result<()> {
    let content = serde_json::from_str::<Fields>(raw)?.content;
    let mut stmt = tx.prepare(
        "SELECT day,source,prior,after FROM writing_events WHERE uid=? AND rev<=? ORDER BY rev",
    )?;
    let events = stmt
        .query_map(params![uid, version], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
            ))
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    let base: String = tx.query_row(
        "SELECT coalesce(json_extract(base,'$.content'),'') FROM notes WHERE uid=?",
        [uid],
        |r| r.get(0),
    )?;
    let mut remaining = (count(&content) - count(&base)).max(0);
    // 模拟端按最终保留的净增量限制额度，导入原文排除。
    for (day, source, before, after) in events {
        let delta = (count(&after) - count(&before)).max(0).min(remaining);
        remaining -= delta;
        if source != "edit" || delta == 0 {
            continue;
        }
        tx.execute(
            "INSERT INTO mock_days VALUES(?1,?2,min(50,?2/20)) ON CONFLICT(day)
          DO UPDATE SET words=words+?2,xp=min(50,(words+?2)/20)",
            params![day, delta],
        )?;
    }
    Ok(())
}

// 固定请求后提交模拟端，最后单独确认。三步各自可在进程重启后重放。
fn upload(c: &mut Connection, uid: &str, drop_reply: bool) -> Result<()> {
    c.execute("UPDATE outbox SET op=?1,(frozen,version,expected)=(SELECT fields,rev,cloud FROM notes WHERE uid=?2) WHERE uid=?2 AND op IS NULL",params![uuid(),uid])?;
    let tx = c.transaction()?;
    let (op, raw, rev, base): (String, String, i64, i64) = tx.query_row(
        "SELECT op,frozen,version,expected FROM outbox WHERE uid=?",
        [uid],
        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
    )?;
    if !tx
        .prepare("SELECT 1 FROM mock_receipts WHERE op=?")?
        .exists([&op])?
    {
        let version: i64 = tx.query_row(
            "SELECT coalesce((SELECT version FROM mock_notes WHERE uid=?),0)",
            [uid],
            |r| r.get(0),
        )?;
        if version != base {
            tx.execute(
                "UPDATE outbox SET op=NULL,frozen=NULL,version=NULL,expected=NULL WHERE uid=?",
                [uid],
            )?;
            tx.commit()?;
            return Ok(());
        }
        tx.execute("INSERT OR IGNORE INTO mock_assets SELECT uid,kind,bytes FROM assets WHERE instr(?1,uid)>0",[&raw])?;
        remote(&tx, uid, &raw, base)?;
        settle(&tx, uid, rev, &raw)?;
        tx.execute(
            "INSERT INTO mock_receipts VALUES(?,?,?)",
            params![op, uid, base + 1],
        )?;
    }
    tx.commit()?;
    if drop_reply {
        return Err("模拟回执丢失".into());
    }
    let tx = c.transaction()?;
    tx.execute("UPDATE notes SET base=?1,cloud=?2,server_id=(SELECT id FROM mock_notes WHERE uid=?3) WHERE uid=?3",params![raw,base+1,uid])?;
    tx.execute(
        "DELETE FROM writing_events WHERE uid=? AND rev<=?",
        params![uid, rev],
    )?;
    tx.execute(
        "DELETE FROM outbox WHERE uid=?1 AND version=(SELECT rev FROM notes WHERE uid=?1)",
        [uid],
    )?;
    tx.execute(
        "UPDATE outbox SET op=NULL,frozen=NULL,version=NULL,expected=NULL WHERE uid=?",
        [uid],
    )?;
    tx.commit()?;
    Ok(())
}

fn receive(c: &mut Connection) -> Result<()> {
    let tx = c.transaction()?;
    tx.execute("INSERT OR IGNORE INTO inbox SELECT seq,m.uid,version,fields,m.id FROM mock_changes e JOIN mock_notes m ON e.uid=m.uid
       WHERE seq>(SELECT cursor FROM workspace) ORDER BY seq LIMIT 50",[])?;
    tx.execute(
        "UPDATE workspace SET cursor=max(cursor,coalesce((SELECT max(seq) FROM inbox),0))",
        [],
    )?;
    tx.commit()?;
    Ok(())
}
pub fn consume(c: &mut Connection) -> Result<bool> {
    let tx = c.transaction()?;
    let Some((seq, uid, version, raw, server)) = tx
        .query_row(
            "SELECT seq,uid,version,fields,server_id FROM inbox WHERE uid NOT IN (SELECT uid FROM outbox JOIN packets USING(op)) ORDER BY seq LIMIT 1",
            [],
            |r| {
                Ok((
                    r.get::<_, i64>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, i64>(2)?,
                    r.get::<_, String>(3)?,
                    r.get::<_, i64>(4)?,
                ))
            },
        )
        .optional()?
    else {
        return Ok(false);
    };
    if tx
        .prepare("SELECT 1 FROM notes JOIN outbox USING(uid) WHERE uid=? AND cloud<?")?
        .exists(params![uid, version])?
    {
        tx.execute("INSERT INTO recovery SELECT n.uid,json_set(n.fields,'$.content',k.draft),n.base,k.remote,? FROM notes n JOIN conflicts k USING(uid) WHERE n.uid=? AND k.version<? AND k.draft IS NOT NULL",params![now(),uid,version])?;
        tx.execute("INSERT INTO conflicts(uid,remote,version) VALUES(?,?,?) ON CONFLICT(uid)
           DO UPDATE SET remote=excluded.remote,version=excluded.version,choices='[]',draft=NULL WHERE version<excluded.version",params![uid,raw,version])?;
    } else {
        tx.execute("INSERT INTO notes(uid,fields,base,cloud,rev,modified,server_id) VALUES(?1,?2,?2,?3,1,?4,?5)
           ON CONFLICT(uid) DO UPDATE SET fields=?2,base=?2,cloud=?3,rev=rev+1,modified=?4 WHERE cloud<?3",
           params![uid,raw,version,now(),server])?;
    }
    tx.execute("DELETE FROM inbox WHERE seq=?", [seq])?;
    tx.commit()?;
    Ok(true)
}

pub fn sync(c: &mut Connection) -> Result<Value> {
    if store::status(c)?["online"] != true {
        return Err("已暂停同步".into());
    }
    for retry in [true, false] {
        let pending=c.prepare("SELECT uid FROM outbox WHERE (op IS NOT NULL)=? AND uid NOT IN (SELECT uid FROM conflicts)")?
          .query_map([retry],|r|r.get::<_,String>(0))?.collect::<rusqlite::Result<Vec<_>>>()?;
        for uid in pending {
            upload(c, &uid, false)?
        }
        loop {
            receive(c)?;
            if !consume(c)? {
                break;
            }
            while consume(c)? {}
        }
    }
    c.execute("UPDATE workspace SET last_sync=?", [now()])?;
    let ids = c
        .prepare("SELECT id FROM notes JOIN conflicts USING(uid)")?
        .query_map([], |r| r.get::<_, i64>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(json!(ids))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn lost_response_and_later_edit() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let mut c = vault::open(dir.path())?;
        let mut f = json!({"fields":{"title":"离线","content":"字".repeat(80),"folderId":"0","noteType":1,"tagNames":[],"deleted":false,"top":false}});
        let mut n = store::save(&mut c, &f)?;
        let uid = n["uid"].as_str().unwrap().to_owned();
        for _ in 0..3 {
            assert!(upload(&mut c, &uid, true).is_err());
        }
        n["fields"]["title"] = json!("在途输入");
        f = store::save(&mut c, &n)?;
        assert!(store::save(&mut c, &n).is_err());
        drop(c);
        let mut c = vault::open(dir.path())?;
        sync(&mut c)?;
        assert_eq!(store::status(&c)?["xp"], 4);
        assert_eq!(store::status(&c)?["total"], 3);
        assert_eq!(get_title(&c, f["id"].as_i64().unwrap())?, "在途输入");
        assert_eq!(store::status(&c)?["pending"], 0);
        Ok(())
    }
    fn get_title(c: &Connection, id: i64) -> Result<String> {
        Ok(store::get(c, id)?["fields"]["title"]
            .as_str()
            .unwrap()
            .into())
    }
    #[test]
    fn crash_after_inbox_and_conflict() -> Result<()> {
        let dir = tempfile::tempdir()?;
        let mut c = vault::open(dir.path())?;
        receive(&mut c)?;
        assert!(consume(&mut c)?);
        drop(c);
        let mut c = vault::open(dir.path())?;
        sync(&mut c)?;
        let mut n = store::get(&c, 1)?;
        n["fields"]["content"] = json!("本机");
        store::save(&mut c, &n)?;
        change(&mut c, &json!({"id":1,"content":"网页","version":1}))?;
        assert_eq!(sync(&mut c)?, json!([1]));
        assert_eq!(store::get(&c, 1)?["fields"]["content"], "本机");
        Ok(())
    }
}
