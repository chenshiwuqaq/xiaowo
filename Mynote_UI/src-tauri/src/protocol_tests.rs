use super::*;
fn fields(text: &str) -> Value {
    json!({"title":"实验","content":text,"folderId":"0","noteType":1,"tagNames":[],"top":false,"deleted":false})
}
#[test]
fn upload_requires_server_and_local_consent() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let c = vault::open_workspace(tmp.path(), false)?;
    let api = fake_api()?;
    catalog(&c, &json!({"writable":true,"total":0}))?;
    assert!(!may_upload(&c)?);
    assert_eq!(cloud::status(&c, &api)?["writable"], false);
    c.execute(
        "UPDATE workspace SET prefs=?",
        [json!({"upload":true}).to_string()],
    )?;
    assert!(may_upload(&c)?);
    assert_eq!(cloud::status(&c, &api)?["writable"], true);
    catalog(&c, &json!({"writable":false,"total":0}))?;
    assert!(!may_upload(&c)?);
    Ok(())
}
fn fake_api() -> Result<Cloud> {
    Cloud::restore(https::Credentials {
        user: 88,
        token: String::new(),
        name: "fixture".into(),
    })
}
#[test]
fn frozen_retry_ignores_later_edits_and_wrong_receipt() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    let api = fake_api()?;
    let mut n = store::save(&mut c, &json!({"fields":fields("首次")}))?;
    let key = uid(&n["uid"])?;
    let data = packet(&mut c, &api, &key)?.unwrap();
    n["fields"] = fields("在途新稿");
    store::save(&mut c, &n)?;
    drop(c);
    let mut c = vault::reopen(tmp.path())?;
    assert_eq!(data, packet(&mut c, &api, &key)?.unwrap());
    let mut receipt = json!({"opId":uuid(),"revision":"1","serverId":"17"});
    assert!(ack(&mut c, &key, &data, &receipt).is_err());
    assert_eq!(store::status(&c)?["pending"], 1);
    receipt["opId"] = data["operations"][0]["opId"].clone();
    ack(&mut c, &key, &data, &receipt)?;
    assert_eq!(store::status(&c)?["pending"], 1);
    let next = packet(&mut c, &api, &key)?.unwrap();
    assert_eq!(next["operations"][0]["baseRev"], "1");
    assert_eq!(next["operations"][0]["fields"], fields("在途新稿"));
    assert_eq!(next["operations"][0]["events"][0]["before"], "首次");
    assert_ne!(next["operations"][0]["opId"], receipt["opId"]);
    Ok(())
}
#[test]
fn tombstone_does_not_resurrect_pending_text() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    let key = uuid();
    receive(
        &c,
        &json!({"noteUid":key,"serverId":"99","revision":"1","fields":fields("初稿")}),
    )?;
    simulation::consume(&mut c)?;
    let mut n = store::get(&c, 1)?;
    n["fields"] = fields("独有内容");
    store::save(&mut c, &n)?;
    let tx = c.transaction()?;
    deleted(&tx, &key)?;
    tx.commit()?;
    assert!(store::list(&c, &json!({"term":"独有内容"}))?
        .as_array()
        .unwrap()
        .is_empty());
    assert_eq!(store::status(&c)?["pending"], 0);
    assert_eq!(
        c.query_row("SELECT local FROM recovery", [], |r| parse(r.get(0)?))?,
        fields("独有内容")
    );
    Ok(())
}
#[test]
fn editor_races_and_legacy_transition_are_recoverable() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    let key = uuid();
    let mut snap = json!({"noteUid":key,"serverId":"72","revision":"1","fields":fields("原文")});
    receive(&c, &snap)?;
    simulation::consume(&mut c)?;
    let mut local = store::get(&c, 1)?;
    local["fields"] = fields("输入中");
    snap["fields"] = fields("远端");
    snap["revision"] = json!("2");
    receive(&c, &snap)?;
    simulation::consume(&mut c)?;
    assert!(store::save(&mut c, &local).is_err());
    local["race"] = json!(true);
    let saved = store::save(&mut c, &local)?;
    assert_eq!(saved["fields"], fields("输入中"));
    assert_eq!(saved["remote"], fields("远端"));
    assert_eq!(saved["base"], fields("原文"));
    c.execute("INSERT INTO legacy_seen VALUES(72,'legacy')", [])?;
    snap["noteUid"] = json!(uuid());
    snap["revision"] = json!("1");
    let tx = c.transaction()?;
    receive(&tx, &snap)?;
    tx.commit()?;
    simulation::consume(&mut c)?;
    let migrated = store::get(&c, 1)?;
    assert_eq!(migrated["uid"], snap["noteUid"]);
    assert_eq!(migrated["fields"], fields("输入中"));
    assert_eq!(migrated["remote"], fields("远端"));
    assert_eq!(store::status(&c)?["pending"], 1);
    Ok(())
}

#[test]
fn missing_legacy_keeps_identity_and_draft() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    let key = uuid();
    receive(
        &c,
        &json!({"noteUid":key,"serverId":"71","revision":"1","fields":fields("旧稿")}),
    )?;
    simulation::consume(&mut c)?;
    c.execute("INSERT INTO legacy_seen VALUES(71,'a')", [])?;
    let mut n = store::get(&c, 1)?;
    n["fields"] = fields("独有的修改");
    store::save(&mut c, &n)?;
    catalog(&c, &json!({"total":0,"writable":true}))?;
    drop(c);
    let c = vault::reopen(tmp.path())?;
    let n = store::get(&c, 1)?;
    assert_eq!(n["uid"], key);
    assert_eq!(n["fields"], fields("独有的修改"));
    assert_eq!(n["sync"]["kind"], "missing");
    assert_eq!(store::status(&c)?["pending"], 1);
    Ok(())
}

#[test]
fn canonical_image_after_restart_and_remote_edit() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    let local = files::image(&c, "iVBORw0KGgo=")?;
    let local = string(&local)?;
    let url = format!("/upload/image/2026-12-28/{}.png", uuid());
    let n = store::save(
        &mut c,
        &json!({"fields":fields(&format!("![图]({local})\n初稿"))}),
    )?;
    assert!(string(&n["fields"]["content"])?.contains(files::PREFIX));
    c.execute(
        "INSERT INTO asset_links VALUES(?,?,?)",
        params![local.trim_start_matches(files::PREFIX), uuid(), url],
    )?;
    let key = uid(&n["uid"])?;
    let data = packet(&mut c, &fake_api()?, &key)?.unwrap();
    assert!(!data.to_string().contains(files::PREFIX));
    ack(
        &mut c,
        &key,
        &data,
        &json!({"opId":data["operations"][0]["opId"],"serverId":"11","revision":"1","settlement":"CONFIRMED"}),
    )?;
    drop(c);
    let mut c = vault::reopen(tmp.path())?;
    files::attachment(&c, url.trim_start_matches('/'))?;
    let mut n = store::get(&c, 1)?;
    assert_eq!(n["base"], data["operations"][0]["fields"]);
    assert_eq!(n["base"], n["fields"]);
    n["fields"]["title"] = json!("新标题");
    store::save(&mut c, &n)?;
    receive(
        &c,
        &json!({"noteUid":key,"serverId":"11","revision":"2","fields":fields(&format!("![图]({url})\n网页修改"))}),
    )?;
    simulation::consume(&mut c)?;
    let n = store::get(&c, 1)?;
    assert_eq!(n["fields"]["content"], n["base"]["content"]);
    assert_eq!(n["remote"]["title"], n["base"]["title"]);
    Ok(())
}

#[test]
fn pending_settlement_survives_ack() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    let n = store::save(&mut c, &json!({"fields":fields("跨日修改")}))?;
    let key = uid(&n["uid"])?;
    let data = packet(&mut c, &fake_api()?, &key)?.unwrap();
    ack(
        &mut c,
        &key,
        &data,
        &json!({"opId":data["operations"][0]["opId"],"serverId":"22","revision":"1","settlement":"PENDING"}),
    )?;
    assert_eq!(store::status(&c)?["pending"], 0);
    assert_eq!(store::status(&c)?["events"], 1);
    let op = string(&data["operations"][0]["opId"])?;
    drop(c);
    let c = vault::reopen(tmp.path())?;
    assert!(confirm_events(
        &c,
        op,
        &json!({"opId":uuid(),"status":"DUPLICATE","settlement":"CONFIRMED"})
    )
    .is_err());
    assert_eq!(store::status(&c)?["held"], 1);
    assert_eq!(
        confirm_events(
            &c,
            op,
            &json!({"opId":op,"status":"DUPLICATE","settlement":"CONFIRMED"})
        )?,
        1
    );
    assert_eq!(store::status(&c)?["events"], 0);
    assert_eq!(store::get(&c, 1)?["cloud"], 1);
    Ok(())
}

#[test]
fn legacy_page_restart_two_accounts_and_inventory() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let a = dir.path().join("a");
    let mut c = vault::open_workspace(&a, false)?;
    let mut b = vault::open_workspace(&dir.path().join("b"), false)?;
    // Populate the exact v3 schema, including the two independent accounts' overlapping ids.
    for db in [&mut c, &mut b] {
        db.execute_batch(
            "DROP VIEW sync_info; DROP TABLE sync_issue; DROP TABLE confirmed;
            DROP TABLE legacy_missing; DROP TABLE held_events;
            UPDATE workspace SET prefs=json_object('upload',json('true')); PRAGMA user_version=3;",
        )?;
    }
    for (db, id, folder) in [(&c, 11, "1"), (&c, 12, "2"), (&b, 11, "3")] {
        let mut f = fields("同名初稿");
        f["folderId"] = json!(folder);
        let raw = f.to_string();
        let key = uuid();
        db.execute("INSERT INTO notes(uid,server_id,fields,base,rev,cloud,modified) VALUES(?1,?2,?3,?3,1,4,0)",params![key,id,raw])?;
        db.execute("INSERT INTO legacy_seen VALUES(?,'v3')", [id])?;
        db.execute("INSERT INTO outbox(uid) VALUES(?)", [&key])?;
        db.execute(
            "INSERT INTO writing_events VALUES(?,?,2,'2026-12-27','edit','同名初稿','独有内容')",
            params![uuid(), key],
        )?;
        db.execute(
            "UPDATE notes SET rev=2,fields=json_set(fields,'$.content','独有内容') WHERE uid=?",
            [&key],
        )?;
    }
    let remote = fields("网页修改");
    c.execute("INSERT INTO conflicts(uid,remote,version,draft,choices) SELECT uid,?,5,'人工合并','[1]' FROM notes WHERE id=1",[remote.to_string()])?;
    c.execute(
        "INSERT INTO recovery SELECT uid,fields,base,NULL,0 FROM notes WHERE id=1",
        [],
    )?;
    c.execute(
        "INSERT INTO copy_attempt SELECT uid,rev,99 FROM notes WHERE id=2",
        [],
    )?;
    drop(c);
    drop(b);
    let mut c = vault::open_workspace(&a, false)?;
    let b = vault::open_workspace(&dir.path().join("b"), false)?;
    assert_eq!(store::status(&c)?["prefs"]["upload"], false);
    assert_eq!(vault::backups(&a)?.as_array().unwrap().len(), 1);
    let image = files::image(&c, "iVBORw0KGgo=")?;
    for body in [
        "第一段\n\n第二段\n\n第三段",
        string(&image)?,
        "回收内容",
        "副本的旧稿",
    ] {
        let mut f = fields(body);
        f["deleted"] = json!(body == "回收内容");
        store::save(&mut c, &json!({"fields":f}))?;
    }
    c.execute(
        "INSERT INTO copy_attempt SELECT uid,rev,NULL FROM notes WHERE id=6",
        [],
    )?;
    let boot = json!({"total":2,"maxId":"12","cursor":"33","writable":true});
    begin(&mut c, &boot)?;
    catalog(&c, &boot)?;
    assert!(!may_upload(&c)?);
    let key = uuid();
    let first = json!({"noteUid":key,"serverId":"11","revision":"1","fields":remote});
    assert!(accept_page(
        &mut c,
        &json!({"items":[first],"afterId":"12","hasMore":true}),
        0,
        12
    )
    .is_err());
    assert_ne!(store::get(&c, 1)?["uid"], key);
    assert!(accept_page(
        &mut c,
        &json!({"items":[first],"afterId":"11","hasMore":true}),
        0,
        12
    )?);
    drop(c);
    let mut c = vault::open_workspace(&a, false)?;
    assert_eq!(
        c.query_row("SELECT after_id FROM cloud_state", [], |r| r
            .get::<_, i64>(0))?,
        11
    );
    let second =
        json!({"noteUid":uuid(),"serverId":"12","revision":"2","fields":store::get(&c,2)?["base"]});
    assert!(!accept_page(
        &mut c,
        &json!({"items":[second],"afterId":"12","hasMore":false}),
        11,
        12
    )?);
    while simulation::consume(&mut c)? {}
    let n = store::get(&c, 1)?;
    assert_eq!(n["uid"], key);
    assert_eq!(n["draft"], "人工合并");
    assert_eq!(n["choices"], json!([1]));
    assert_eq!(n["base"]["folderId"], "1");
    assert_eq!(store::get(&c, 2)?["uid"], second["noteUid"]);
    assert_eq!(store::get(&c, 2)?["sync"]["copies"], "2→99");
    assert_eq!(store::get(&b, 1)?["fields"]["folderId"], "3");
    assert_eq!(store::status(&b)?["pending"], 1);
    assert_eq!(store::status(&c)?["pending"], 6);
    for t in ["writing_events", "recovery"] {
        assert!(c
            .prepare(&format!("SELECT 1 FROM {t} WHERE uid=?"))?
            .exists([&key])?);
    }
    c.execute("UPDATE cloud_state SET scan_max=NULL,complete=1", [])?;
    let reviewed = store::inventory(&c)?;
    assert_eq!(reviewed[5]["copies"], "1→待核对");
    let mut update = store::get(&c, 3)?;
    update["fields"]["title"] = json!("重新输入");
    store::save(&mut c, &update)?;
    assert!(store::consent(&mut c, &json!({"enabled":true,"reviewed":reviewed})).is_err());
    let reviewed = store::inventory(&c)?;
    store::consent(&mut c, &json!({"enabled":true,"reviewed":reviewed}))?;
    assert!(may_upload(&c)?);
    c.execute("UPDATE cloud_state SET expired=1", [])?;
    assert!(!may_upload(&c)?);
    store::consent(&mut c, &json!({"enabled":false}))?;
    drop(c);
    let mut c = vault::open_workspace(&a, false)?;
    c.execute("UPDATE cloud_state SET expired=0", [])?;
    assert!(!may_upload(&c)?);
    begin(&mut c, &json!({"maxId":"0","cursor":"88"}))?;
    assert_eq!(store::get(&c, 1)?["draft"], "人工合并");
    assert_eq!(store::status(&c)?["pending"], 6);
    Ok(())
}

#[test]
fn batch_51_checks_revision_and_uid_per_note() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open_workspace(tmp.path(), false)?;
    for i in 1..=51 {
        store::save(&mut c, &json!({"fields":fields(&format!("笔记{i}"))}))?;
    }
    let list = store::list(&c, &json!({"scope":"all"}))?;
    let rows = items(&list)?;
    assert_eq!(rows.len(), 51);
    let page_two = store::list(&c, &json!({"scope":"all","offset":50}))?;
    assert_eq!(page_two[0], rows[50]);
    assert_eq!(
        files::export(&c, &json!({"selected":[rows[1],rows[3]],"images":true}))?,
        0
    );
    let zip = files::EXPORT_DIR.with(|dir| dir.path().join("小窝笔记.zip"));
    let mut archive = zip::ZipArchive::new(std::fs::File::open(zip)?)?;
    assert_eq!(archive.len(), 2);
    for (index, (name, row)) in [("实验.md", &rows[1]), ("实验 (2).md", &rows[3])]
        .iter()
        .enumerate()
    {
        use std::io::Read;
        let mut file = archive.by_index(index)?;
        assert_eq!(file.name(), *name);
        let mut body = String::new();
        file.read_to_string(&mut body)?;
        assert_eq!(body, row["summary"]);
    }
    assert!(files::export(&c, &json!({"selected":rows,"images":true})).is_err());
    let mut stale = store::get(&c, number(&rows[3]["id"])?)?;
    stale["fields"]["title"] = json!("另一端修改");
    let latest = store::save(&mut c, &stale)?;
    for (index, row) in rows.iter().take(50).enumerate() {
        let mut q = row.clone();
        q["action"] = json!("move");
        q["folder"] = json!("4");
        assert_eq!(store::organize(&mut c, &q).is_ok(), index != 3);
    }
    assert_eq!(items(&store::list(&c, &json!({"folder":"4"}))?)?.len(), 49);
    assert_eq!(
        store::get(&c, number(&rows[50]["id"])?)?["fields"]["folderId"],
        "0"
    );
    let mut retry = latest.clone();
    retry["action"] = json!("trash");
    retry["uid"] = json!(uuid());
    assert!(store::organize(&mut c, &retry).is_err());
    retry["uid"] = latest["uid"].clone();
    store::organize(&mut c, &retry)?;
    assert_eq!(
        store::list(&c, &json!({"scope":"trash"}))?[0]["title"],
        "另一端修改"
    );
    assert!(files::export(&c, &json!({"selected":[rows[3]]})).is_err());
    Ok(())
}

#[test]
fn offline_home_only_shows_this_accounts_active_notes() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let mut c = vault::open_workspace(&dir.path().join("a"), false)?;
    let mut first = fields("薄荷观察");
    first["top"] = json!(true);
    store::save(&mut c, &json!({"fields":first}))?;
    let mut second = fields("另一篇");
    second["deleted"] = json!(true);
    store::save(&mut c, &json!({"fields":second}))?;
    c.execute(
        "INSERT INTO home_cache VALUES(1,?)",
        [json!({"updated":42}).to_string()],
    )?;
    drop(c);
    let home = store::home(&vault::open_workspace(&dir.path().join("a"), false)?)?;
    assert_eq!(home["recent"], home["pinned"]);
    assert_eq!(items(&home["recent"])?.len(), 1);
    assert_eq!(home["stats"]["updated"], 42);
    assert!(number(&home["estimate"])? > 0);
    let b = store::home(&vault::open_workspace(&dir.path().join("b"), false)?)?;
    assert_eq!(b["stats"], Value::Null);
    assert_eq!(b["estimate"], 0);
    assert!(items(&b["recent"])?.is_empty());
    Ok(())
}

// Drive the real synchronization loop through fixed HTTP responses. This fixture
// cannot contact a server, create accounts, or fall back to the live transport.
#[test]
fn legacy_to_v1_reset_paused_receipt_and_retry() -> Result<()> {
    use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};
    let phase = Arc::new(AtomicUsize::new(0));
    let stage = phase.clone();
    let mut api = fake_api()?;
    let sent = Arc::new(Mutex::new(Vec::<Value>::new()));
    let pushes = sent.clone();
    let copies = Arc::new(AtomicUsize::new(0));
    let attempts = copies.clone();
    let key = uuid();
    let cloud_key = key.clone();
    api.fixture = Some(Arc::new(move |request| {
        let step = stage.load(SeqCst);
        let path = request.url().path().strip_prefix("/api").unwrap();
        let query = request.url().query().unwrap_or("");
        let snapshot =
            json!({"serverId":"91","revision":"1","noteUid":cloud_key,"fields":fields("旧稿")});
        let body = match (request.method().as_str(), path) {
            ("GET", "/user/profile") => json!({"id":88,"noteTypes":{"items":[]}}),
            ("GET", "/user/growth") => json!({"xp":0}),
            ("GET", "/folder/tree" | "/tag/list" | "/note/trash") => json!([]),
            ("GET", "/note/list") => json!([{"id":91}]),
            ("GET", "/note/91") => {
                json!({"id":91,"content":"旧稿","title":"实验","folderId":0,"noteType":1,"tags":[]})
            }
            ("POST", "/note") if step == 0 => {
                attempts.fetch_add(1, SeqCst);
                return Err("模拟副本响应丢失".into());
            }
            ("GET", "/sync/v1/bootstrap") if step == 0 => Value::Null,
            ("GET", "/sync/v1/bootstrap") => {
                json!({"userId":"88","protocol":1,"writable":step>=2 && step!=4,
                "maxId":"91","total":1,"cursor":if step>=2{"9"}else{"2"}})
            }
            ("GET", "/sync/v1/notes") => json!({"items":[snapshot],"afterId":"91","hasMore":false}),
            ("GET", "/sync/v1/changes") if step >= 2 && query.starts_with("after=2&") => {
                json!({"status":"RESET_REQUIRED"})
            }
            ("GET", "/sync/v1/changes") => {
                json!({"items":[],"nextCursor":if step>=2{"9"}else{"2"},"hasMore":false})
            }
            ("POST", "/sync/v1/push") if step == 3 || step == 5 => {
                let payload: Value =
                    serde_json::from_slice(request.body().unwrap().as_bytes().unwrap())?;
                pushes.lock().unwrap().push(payload.clone());
                if step == 3 {
                    return Err("模拟回执丢失".into());
                }
                json!([{"status":"DUPLICATE","opId":payload["operations"][0]["opId"],"serverId":"91","revision":"2","settlement":"CONFIRMED"}])
            }
            _ => panic!("unexpected {} {path} at phase {step}", request.method()),
        };
        Ok(body)
    }));
    let dir = tempfile::tempdir()?;
    let mut c = vault::open_workspace(dir.path(), false)?;
    let run = |c: &mut Connection| cloud::run(c, &api, "sync", &json!({}));
    run(&mut c)?;
    let mut note = store::get(&c, 1)?;
    note["fields"] = fields("本地草稿");
    let note = store::save(&mut c, &note)?;
    assert!(cloud::run(&mut c, &api, "copy", &note).is_err());
    drop(c);
    let mut c = vault::open_workspace(dir.path(), false)?;
    assert!(cloud::run(&mut c, &api, "copy", &note).is_err());
    assert_eq!(copies.load(SeqCst), 1);
    phase.store(1, SeqCst);
    run(&mut c)?;
    assert_eq!(store::get(&c, 1)?["uid"], key);
    let reviewed = store::inventory(&c)?;
    assert_eq!(reviewed[0]["copies"], "2→待核对");
    let consent = json!({"enabled":true,"reviewed":reviewed});
    assert!(store::consent(&mut c, &consent).is_err());
    phase.store(2, SeqCst);
    run(&mut c)?;
    assert_eq!(
        c.query_row("SELECT cursor FROM workspace", [], |r| r.get::<_, i64>(0))?,
        9
    );
    assert!(sent.lock().unwrap().is_empty());
    store::consent(&mut c, &consent)?;
    phase.store(3, SeqCst);
    for _ in 0..3 {
        assert!(run(&mut c).is_err());
    }
    store::consent(&mut c, &json!({"enabled":false}))?;
    drop(c);
    let mut c = vault::open_workspace(dir.path(), false)?;
    run(&mut c)?;
    let reviewed = store::inventory(&c)?;
    store::consent(&mut c, &json!({"enabled":true,"reviewed":reviewed}))?;
    phase.store(4, SeqCst);
    run(&mut c)?;
    assert_eq!(sent.lock().unwrap().len(), 3);
    assert_eq!(store::get(&c, 1)?["sync"]["kind"], "retry");
    phase.store(5, SeqCst);
    run(&mut c)?;
    let all = sent.lock().unwrap();
    assert_eq!(all.len(), 4);
    assert!(all.iter().all(|p| p == &all[0]));
    assert_eq!(all[0]["operations"][0]["kind"], "UPDATE");
    assert_eq!(all[0]["operations"][0]["noteUid"], key);
    assert_eq!(store::get(&c, 1)?["sync"]["kind"], "confirmed");
    assert_eq!(store::status(&c)?["pending"], 0);
    Ok(())
}

#[test]
fn failed_image_is_retryable_without_publishing_local_urls() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let mut c = vault::open_workspace(dir.path(), false)?;
    let mut api = fake_api()?;
    let image=files::image(&c,"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZlqYAAAAASUVORK5CYII=")?;
    let local = string(&image)?;
    let sha = local.trim_start_matches(files::PREFIX).to_owned();
    let len = files::attachment(&c, &sha)?.1.len();
    let url = format!("/upload/image/202612/{}.png", uuid());
    let link = url.clone();
    let asset = uuid();
    c.execute(
        "INSERT INTO asset_links VALUES(?,?,NULL)",
        params![sha, asset],
    )?;
    catalog(&c, &json!({"writable":true,"total":0}))?;
    c.execute("UPDATE cloud_state SET complete=1", [])?;
    store::save(
        &mut c,
        &json!({"fields":fields(&format!("![图]({local})"))}),
    )?;
    store::save(&mut c, &json!({"fields":fields("其他篇")}))?;
    let reviewed = store::inventory(&c)?;
    store::consent(&mut c, &json!({"enabled":true,"reviewed":reviewed}))?;
    let failed = std::sync::atomic::AtomicBool::new(false);
    api.fixture = Some(Arc::new(move |request| {
        if request.url().path() == "/api/sync/v1/assets" {
            let size = if failed.swap(true, std::sync::atomic::Ordering::SeqCst) {
                len
            } else {
                len + 1
            };
            return Ok(json!({"assetUid":asset,"sha256":sha,"size":size,"url":link}));
        }
        assert_eq!(request.url().path(), "/api/sync/v1/push");
        let payload: Value = serde_json::from_slice(request.body().unwrap().as_bytes().unwrap())?;
        assert!(!payload.to_string().contains(files::PREFIX));
        let sent = &payload["operations"][0];
        let server = if sent["fields"]["content"] == "其他篇" {
            "13"
        } else {
            "12"
        };
        Ok(
            json!([{"status":"APPLIED","opId":sent["opId"],"serverId":server,"revision":"1","settlement":"CONFIRMED"}]),
        )
    }));
    push(&mut c, &api, false, None)?;
    assert_eq!(store::get(&c, 1)?["sync"]["kind"], "asset");
    assert_eq!(store::get(&c, 2)?["sync"]["kind"], "confirmed");
    assert_eq!(
        store::list(&c, &json!({"scope":"pending","kind":"asset"}))?[0]["id"],
        1
    );
    drop(c);
    let mut c = vault::reopen(dir.path())?;
    push(&mut c, &api, false, Some(1))?;
    assert_eq!(store::status(&c)?["pending"], 0);
    assert!(assets::missing(&c, &format!("![图]({url})"))?.is_empty());
    assert!(files::attachment(&c, url.trim_start_matches('/')).is_ok());
    Ok(())
}
