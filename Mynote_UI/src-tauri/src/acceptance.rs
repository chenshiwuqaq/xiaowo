use crate::*;

#[test]
fn upgrade_protects_pending_and_rejects_future() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let path = tmp.path();
    let mut c = vault::open(path)?;
    simulation::sync(&mut c)?;
    let mut n = store::get(&c, 1)?;
    n["fields"]["title"] = json!("升级前的草稿");
    store::save(&mut c, &n)?;
    c.execute_batch("ALTER TABLE conflicts DROP COLUMN draft; DROP INDEX notes_recent; DROP INDEX writing_note; PRAGMA user_version=1;")?;
    drop(c);
    let c = vault::open(path)?;
    assert_eq!(store::status(&c)?["pending"], 1);
    let time = vault::backups(path)?[0].as_i64().unwrap();
    let restored = vault::contents(path, time)?;
    assert!(restored
        .as_array()
        .unwrap()
        .iter()
        .any(|r| r["fields"]["title"] == "升级前的草稿"));
    c.execute_batch("PRAGMA user_version=6;")?;
    drop(c);
    assert!(vault::open(path).is_err());
    Ok(())
}

#[test]
fn draft_survives_restart_and_cloud_race() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open(tmp.path())?;
    simulation::sync(&mut c)?;
    let mut n = store::get(&c, 1)?;
    n["fields"]["content"] = json!("25");
    store::save(&mut c, &n)?;
    simulation::change(&mut c, &json!({"id":1,"version":1,"content":"27"}))?;
    simulation::sync(&mut c)?;
    let mut conflict = store::get(&c, 1)?;
    conflict["choices"] = json!(["both"]);
    conflict["draft"] = json!("25 或 27");
    store::resolve(&mut c, &conflict)?;
    drop(c);
    let mut c = vault::open(tmp.path())?;
    assert_eq!(store::get(&c, 1)?["draft"], "25 或 27");
    simulation::change(&mut c, &json!({"id":1,"version":2,"content":"29"}))?;
    simulation::sync(&mut c)?;
    conflict["choices"] = Value::Null;
    assert!(store::resolve(&mut c, &conflict).is_err());
    assert_eq!(store::get(&c, 1)?["remote"]["content"], "29");
    Ok(())
}

#[test]
fn attachment_and_import() -> Result<()> {
    let dir = tempfile::tempdir()?;
    let mut c = vault::open(dir.path())?;
    assert!(files::image(&c, "PHN2Zz4=").is_err());
    let url=files::image(&c,"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZlqYAAAAASUVORK5CYII=")?;
    let uid = url.as_str().unwrap().strip_prefix(files::PREFIX).unwrap();
    assert_eq!(files::attachment(&c, uid)?.0, "png");
    let mut n = json!({"fields":{"title":"导入","content":format!("{} ![图]({})","字".repeat(1000),url.as_str().unwrap()),
        "folderId":"1","noteType":1,"tagNames":["旅行"],"deleted":false,"top":true},"import":true});
    n = store::save(&mut c, &n)?;
    simulation::sync(&mut c)?;
    assert_eq!(store::status(&c)?["xp"], 0);
    assert_eq!(
        store::list(&c, &json!({"folder":"1","tag":"旅行"}))?[0]["id"],
        n["id"]
    );
    assert_eq!(
        c.query_row("SELECT count(*) FROM mock_assets", [], |r| r
            .get::<_, i64>(0))?,
        1
    );
    Ok(())
}

#[test]
#[ignore = "需单独运行的合成库性能测试"]
fn benchmark() -> Result<()> {
    use std::time::Instant;
    let dir = tempfile::tempdir()?;
    let mut c = vault::open(dir.path())?;
    let start = Instant::now();
    index_fixture(&mut c)?;
    println!("index {:?}", start.elapsed());
    drop(c);
    let start = Instant::now();
    let mut c = vault::open(dir.path())?;
    let mut n = store::get(&c, 1)?;
    println!("open and read {:?}", start.elapsed());
    let long_id: i64 = c.query_row("SELECT max(id) FROM notes", [], |r| r.get(0))?;
    let start = Instant::now();
    let mut long = store::get(&c, long_id)?;
    println!("2 MiB read {:?}", start.elapsed());
    long["fields"]["content"] = json!(format!("{}。", long["fields"]["content"].as_str().unwrap()));
    let start = Instant::now();
    let saved = store::save(&mut c, &long)?;
    println!("2 MiB save {:?}", start.elapsed());
    assert_eq!(long["fields"], saved["fields"]);
    for term in ["实验记录", "实验", "字不存在"] {
        let mut times = vec![];
        for _ in 0..20 {
            let start = Instant::now();
            let result = store::list(&c, &json!({"term":term,"scope":"all"}))?;
            if term != "字不存在" {
                assert_eq!(result.as_array().unwrap().len(), 51)
            }
            times.push(start.elapsed())
        }
        times.sort();
        println!("search {term} P95 {:?}", times[18]);
    }
    let mut times = vec![];
    for i in 0..20 {
        n["fields"]["title"] = json!(format!("test{i}"));
        let start = Instant::now();
        n = store::save(&mut c, &n)?;
        times.push(start.elapsed());
    }
    times.sort();
    println!("save P95 {:?}", times[18]);
    Ok(())
}

#[test]
fn disk_full_rolls_back_content_queue_and_credit() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let mut c = vault::open(tmp.path())?;
    simulation::sync(&mut c)?;
    let original = store::get(&c, 1)?;
    let mut next = original.clone();
    next["fields"]["content"] = json!("本机写入空间不足".repeat(60000));
    let pages: i64 = c.query_row("PRAGMA page_count", [], |r| r.get(0))?;
    c.pragma_update(None, "max_page_count", pages)?;
    let err = store::save(&mut c, &next).unwrap_err();
    assert_eq!(
        err.downcast_ref::<rusqlite::Error>()
            .and_then(|e| e.sqlite_error_code()),
        Some(rusqlite::ErrorCode::DiskFull)
    );
    drop(c);
    let mut c = vault::open(tmp.path())?;
    assert_eq!(original, store::get(&c, 1)?);
    assert_eq!(store::status(&c)?["pending"], 0);
    assert_eq!(store::status(&c)?["events"], 0);
    next["source"] = json!("ai");
    next["fields"]["content"] = json!("合成助手结果");
    let saved = store::save(&mut c, &next)?;
    assert_eq!(saved["fields"]["content"], "合成助手结果");
    let source: String = c.query_row(
        "SELECT source FROM writing_events WHERE uid=?",
        [saved["uid"].as_str().unwrap()],
        |r| r.get(0),
    )?;
    assert_eq!(source, "ai");
    Ok(())
}

#[test]
fn interrupted_cache_upgrade_leaves_v4_backup_readable() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let path = tmp.path();
    let mut c = vault::open(path)?;
    simulation::sync(&mut c)?;
    let mut n = store::get(&c, 1)?;
    n["fields"]["title"] = json!("升级失败恢复");
    store::save(&mut c, &n)?;
    c.execute_batch(
        "DROP TABLE desk_cache; CREATE INDEX desk_cache ON notes(id); PRAGMA user_version=4",
    )?;
    drop(c);
    assert!(vault::open(path).is_err());
    let time = vault::backups(path)?[0].as_i64().unwrap();
    assert!(vault::contents(path, time)?
        .as_array()
        .unwrap()
        .iter()
        .any(|n| n["fields"]["title"] == "升级失败恢复"));
    Ok(())
}

fn index_fixture(c: &mut Connection) -> Result<()> {
    let tx = c.transaction()?;
    for id in 0..10001 {
        let body = if id == 10000 {
            "长".repeat(699050)
        } else {
            format!(
                "第{id}篇。{}{}",
                if id % 100 == 0 {
                    "实验记录"
                } else {
                    "普通笔记"
                },
                "窗边的薄荷。".repeat(226)
            )
        };
        let fields = json!({"title":format!("记录{id}"),"content":body,"folderId":"1","noteType":1,"tagNames":[],"deleted":false,"top":false});
        tx.execute(
            "INSERT INTO notes(uid,fields,rev,cloud,modified) VALUES(?,?,1,0,?)",
            params![uuid(), fields.to_string(), id],
        )?;
    }
    tx.commit()?;

    Ok(())
}

// Separate process only. Both the webview profile and SQLCipher keys live in the test directory.
#[test]
#[ignore = "真实 WebView2，独立进程与临时资料目录"]
fn offline_window() -> Result<()> {
    use std::time::{Duration, Instant};
    let dir = tempfile::tempdir()?;
    let root = dir.path().to_path_buf();
    let dbdir = root.join("demo-1");
    vault::remember(&root, 1)?;
    let mut c = vault::open(&dbdir)?;
    index_fixture(&mut c)?;
    c.execute("UPDATE workspace SET online=0", [])?;
    c.execute("UPDATE desk_cache SET data='0' WHERE name='guide'", [])?;
    c.execute("UPDATE notes SET modified=? WHERE title='记录20'", [now()])?;
    drop(c);

    let (tx, rx) = std::sync::mpsc::channel();
    let start = Instant::now();
    let exit=tauri::Builder::default().any_thread()
      .setup(move|app|{
        let profile=root.join("webview");
        app.manage(Arc::new(Mutex::new(Workspace{root,..Default::default()})));
        let handle=app.handle().clone();
        std::thread::spawn(move||{
            std::thread::sleep(Duration::from_secs(28));
            handle.exit(1);
        });
        tauri::WebviewWindowBuilder::from_config(app,&app.config().app.windows[0])?
            .data_directory(profile).visible(false)
            .initialization_script(r#"
              window.addEventListener('load',()=>{
                const timer=setInterval(()=>{
                  const nav=document.querySelectorAll('.rail button')[1]
                  if(nav && !nav.hasAttribute('aria-current')){nav.click();return}
                  const body=document.querySelector('.editor .vditor-ir pre.vditor-reset[contenteditable=true]')
                  if(!body?.offsetWidth || !body.innerText.includes('薄荷') || !document.querySelector('#vditor-icon-bold'))return
                  clearInterval(timer)
                  document.title='fixture-editable'
                  const field=document.querySelector('.title')
                  field.value='离线写入验收'
                  field.dispatchEvent(new Event('input',{bubbles:true}))
                  window.dispatchEvent(new KeyboardEvent('keydown',{ctrlKey:true,key:'s'}))
                },20)
              })
            "#)
            .on_document_title_changed(move|w,title|{
              if title=="fixture-editable"{
                let _=tx.send(start.elapsed());
                std::thread::spawn(move||{
                    std::thread::sleep(Duration::from_millis(1100));
                    let _=w.close();
                });
              }
            }).build()?;
        Ok(())
      })
      .invoke_handler(tauri::generate_handler![workspace,online::chat])
      .build(tauri::generate_context!())?.run_return(|_,_|{});
    assert_eq!(exit, 0, "WebView2 验收超时");
    let elapsed = rx.recv_timeout(Duration::from_millis(50))?;
    println!("WebView2 create to editable {elapsed:?}");
    let c = vault::open(&dbdir)?;
    let written: i64 = c.query_row(
        "SELECT COUNT(*) FROM notes WHERE title='离线写入验收'",
        [],
        |r| r.get(0),
    )?;
    assert_eq!(written, 1);
    assert_eq!(store::status(&c)?["pending"], 1);
    Ok(())
}

// This opt-in test runs alone in its own test process. The release build has no endpoint override.
pub static TEST_API: std::sync::OnceLock<(String, Vec<u8>)> = std::sync::OnceLock::new();

#[test]
#[ignore = "需要临时 HTTPS 后端、独立 MySQL 和本机 Ollama"]
fn account_model_window() -> Result<()> {
    use std::time::Duration;
    let dir = tempfile::tempdir()?;
    let root = dir.path().to_owned();
    let port = std::env::var("XW_LOCAL_PORT")?.parse::<u16>()?;
    let model_port = std::env::var("XW_MODEL_PORT")?.parse::<u16>()?;
    let cert = std::fs::read(std::env::var_os("XW_LOCAL_CERT").ok_or("缺少临时证书")?)?;
    TEST_API
        .set((format!("https://127.0.0.1:{port}/api"), cert))
        .map_err(|_| "重复设置")?;
    let script = std::fs::read_to_string(
        std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/account-model.js"),
    )?
    .replace("__MODEL_PORT__", &model_port.to_string());
    let (tx, rx) = std::sync::mpsc::channel();
    let exit = tauri::Builder::default()
        .any_thread()
        .setup(move |app| {
            let profile = root.join("browser");
            app.manage(Arc::new(Mutex::new(Workspace {
                root,
                ..Default::default()
            })));
            let handle = app.handle().clone();
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_secs(240));
                handle.exit(1);
            });
            tauri::WebviewWindowBuilder::from_config(app, &app.config().app.windows[0])?
                .data_directory(profile)
                .visible(true)
                .title("小窝 · 隔离验收")
                .initialization_script(script)
                .on_document_title_changed(move |w, title| {
                    if let Some(stage) = title.strip_prefix("check:") {
                        println!("WebView2 {stage}");
                        if stage == "done" || stage.starts_with("failed") {
                            let _ = tx.send(stage.to_string());
                            w.app_handle().exit(0);
                        }
                    }
                })
                .build()?;
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![workspace, online::chat])
        .build(tauri::generate_context!())?
        .run_return(|_, _| {});
    assert_eq!(exit, 0, "窗口验收超时");
    assert_eq!(rx.recv_timeout(Duration::from_secs(1))?, "done");
    Ok(())
}
