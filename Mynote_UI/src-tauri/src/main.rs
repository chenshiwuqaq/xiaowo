#![windows_subsystem = "windows"]

#[cfg(test)]
mod acceptance;
mod assets;
mod cloud;
mod files;
mod https;
#[cfg(test)]
mod integration;
mod online;
mod protocol;
mod services;
mod simulation;
mod store;
mod updates;
mod vault;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    sync::{Arc, Mutex},
    time::{SystemTime, UNIX_EPOCH},
};
use tauri::Manager;
type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;
fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}
fn uuid() -> String {
    uuid::Uuid::new_v4().to_string()
}
fn parse(s: String) -> rusqlite::Result<Value> {
    serde_json::from_str(&s).map_err(|_| rusqlite::Error::InvalidQuery)
}
#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Fields {
    title: String,
    content: String,
    folder_id: String,
    note_type: u32,
    tag_names: Vec<String>,
    top: bool,
    deleted: bool,
}
#[derive(Default)]
struct Workspace {
    db: Option<Connection>,
    account: u8,
    generation: String,
    root: PathBuf,
    cloud: Option<https::Cloud>,
    network: Arc<Mutex<()>>,
    stream: Option<Arc<std::sync::atomic::AtomicBool>>,
}
type Shared = Arc<Mutex<Workspace>>;

impl Workspace {
    fn dir(&self, id: u8) -> PathBuf {
        if let Some(api) = &self.cloud {
            return self.root.join(format!("production-{}", api.auth.user));
        }
        self.root.join(format!("demo-{id}"))
    }
    fn run(&mut self, op: &str, q: Value, session: &str) -> Result<Value> {
        if self.db.is_none() && session.is_empty() && op == "localSpaces" {
            return Ok(json!([1u8, 2]
                .into_iter()
                .filter(|id| self.dir(*id).join("workspace.db").is_file())
                .collect::<Vec<_>>()));
        }
        if self.db.is_none()
            && session.is_empty()
            && matches!(
                op,
                "register" | "recovery/question" | "recovery/reset" | "check-account"
            )
        {
            return https::account_action(op, &q);
        }
        if op == "web" {
            return online::web(&q);
        }
        if op == "resume" || op == "login" {
            if self.db.is_some() {
                return Err("请先退出当前账号".into());
            }
            let id = if op == "resume" {
                vault::session(&self.root)?
            } else {
                match q["account"].as_u64() {
                    Some(1) => 1,
                    Some(2) => 2,
                    Some(3) => 3,
                    _ => return Err("模拟账号无效".into()),
                }
            };
            if id == 0 {
                return Ok(Value::Null);
            }
            if id > 3 {
                return Err("无法识别登录信息".into());
            }
            let _guard = self
                .network
                .try_lock()
                .map_err(|_| "上次同步正在结束，请稍后重试")?;
            let api = if id == 3 {
                Some(if op == "login" {
                    https::Cloud::login(&q)?
                } else {
                    cloud::restore(&self.root)?
                })
            } else {
                None
            };
            let db = if let Some(ref remote) = api {
                vault::open_workspace(
                    &self.root.join(format!("production-{}", remote.auth.user)),
                    false,
                )?
            } else {
                vault::open(&self.dir(id))?
            };
            if op == "login" {
                db.execute("UPDATE workspace SET online=1", [])?;
                if let Some(ref remote) = api {
                    db.execute("UPDATE cloud_state SET expired=0", [])?;
                    cloud::remember(&self.root, remote)?;
                } else {
                    vault::remember(&self.root, id)?;
                }
            }
            self.cloud = api;
            self.account = id;
            self.generation = uuid();
            self.db = Some(db);
            return Ok(json!({"session":self.generation,"account":id}));
        }
        if session != self.generation {
            return Err("会话已切换".into());
        }
        if matches!(op, "logout" | "cancel" | "online" | "reauth") {
            if let Some(flag) = self.stream.take() {
                flag.store(true, std::sync::atomic::Ordering::Release);
            }
            if op == "cancel" {
                return Ok(Value::Null);
            }
        }
        let dir = self.dir(self.account);
        let db = self.db.as_mut().ok_or("请先登录")?;
        match op {
            "logout" => {
                if self.cloud.is_some() {
                    db.execute("UPDATE workspace SET online=0", [])?;
                }
                vault::remember(&self.root, 0)?;
                self.cloud = None;
                self.db = None;
                self.account = 0;
                self.generation.clear();
            }
            "savedNote" => {
                let server = https::number(&q["serverId"])?;
                let local = db.query_row("SELECT id FROM notes WHERE server_id=? AND json_extract(fields,'$.deleted')=0", [server], |r| r.get::<_, i64>(0))
                    .optional()?.ok_or("笔记尚未同步，请稍后再试")?;
                return Ok(json!(local));
            }
            "status" => {
                return if let Some(api) = &self.cloud {
                    cloud::status(db, api)
                } else {
                    store::status(db)
                }
            }
            "reauth" => {
                let _guard = self.network.try_lock().map_err(|_| "请等待同步结束")?;
                let active = self.cloud.as_ref().ok_or("未连接云端")?;
                let new = https::Cloud::login(&q)?;
                if new.auth.user != active.auth.user {
                    return Err("请验证原账号，切换账号请先退出".into());
                }
                cloud::remember(&self.root, &new)?;
                self.cloud = Some(new);
                db.execute("UPDATE cloud_state SET expired=0", [])?;
                db.execute("UPDATE workspace SET online=1", [])?;
            }
            "missingImages" => {
                let n = store::get(db, https::number(&q["id"])?)?;
                return Ok(json!(assets::missing(
                    db,
                    https::string(&n["fields"]["content"])?
                )?));
            }
            "deskCache" => return services::cache(db, &q),
            "home" => return store::home(db),
            "list" => return store::list(db, &q),
            "get" => return store::get(db, q["id"].as_i64().ok_or("未选择笔记")?),
            "organize" => return store::organize(db, &q),
            "save" => return store::save(db, &q),
            "resolve" => return store::resolve(db, &q),
            "online" => {
                db.execute("UPDATE workspace SET online=?", [q["online"] == true])?;
            }
            "inventory" => return store::inventory(db),
            "upload" if self.cloud.is_some() => {
                let _guard = self.network.try_lock().map_err(|_| "请等待同步结束")?;
                store::consent(db, &q)?;
            }
            "prefs" => {
                db.execute("UPDATE workspace SET prefs=json_set(?,'$.upload',json(coalesce(prefs->'$.upload','false')))", [q.to_string()])?;
            }
            "sync" if self.cloud.is_none() => return simulation::sync(db),
            "simulate" if self.cloud.is_none() => return simulation::change(db, &q),
            "pick" => return files::pick(),
            "export" => return files::export(db, &q),
            "image" => return files::image(db, q["data"].as_str().ok_or("请提供图片")?),
            "cache" if self.cloud.is_some() && q["clear"] == true => {
                db.execute("DELETE FROM assets WHERE original=0 AND uid IN (SELECT uid FROM asset_links WHERE url IS NOT NULL) AND NOT EXISTS(SELECT 1 FROM conflicts)",[])?;
            }
            "cache" if self.cloud.is_none() => {
                if q["clear"] == true {
                    db.execute("DELETE FROM assets WHERE original=0 AND uid IN (SELECT uid FROM mock_assets) AND NOT EXISTS(SELECT 1 FROM conflicts)",[])?;
                } else if store::status(db)?["online"] == true {
                    db.execute("INSERT OR IGNORE INTO assets SELECT uid,kind,bytes,0 FROM mock_assets WHERE uid NOT IN (SELECT uid FROM assets) LIMIT 10",[])?;
                }
            }
            "backup" => vault::backup(&dir, db)?,
            "backups" => return vault::backups(&dir),
            "contents" => return vault::contents(&dir, q["time"].as_i64().ok_or("请选择备份")?),
            "diagnostics" => {
                let s = store::status(db)?;
                let report = json!({"version":env!("CARGO_PKG_VERSION"),"protocol":1,"database":5,
                  "transport":if self.cloud.is_some(){"https"}else{"simulation"},"online":s["online"],"outbox":s["pending"],"inbox":s["inbox"],
                  "conflicts":s["conflicts"],"events":s["events"]});
                let Some(path) = rfd::FileDialog::new()
                    .set_file_name("Xiaowo-diagnostics.json")
                    .add_filter("JSON", &["json"])
                    .save_file()
                else {
                    return Ok(json!(false));
                };
                if path.extension().unwrap_or_default() != "json" {
                    return Err("请选择 JSON 文件".into());
                }
                vault::atomic(&path, &serde_json::to_vec_pretty(&report)?)?;
                return Ok(json!(true));
            }
            "reindex" => {
                let tx = db.transaction()?;
                tx.execute_batch("DELETE FROM notes_fts; INSERT INTO notes_fts(rowid,title,content) SELECT id,title,content FROM notes;")?;
                tx.commit()?;
            }
            "recoveries" => {
                let mut stmt = db
                    .prepare("SELECT local,created FROM recovery ORDER BY created DESC LIMIT 20")?;
                let rows = stmt
                    .query_map([], |r| {
                        Ok(json!({"fields":parse(r.get(0)?)?,"time":r.get::<_,i64>(1)?}))
                    })?
                    .collect::<rusqlite::Result<Vec<_>>>()?;
                return Ok(json!(rows));
            }
            _ => return Err("不支持的操作".into()),
        }
        Ok(Value::Null)
    }
}

fn dispatch(shared: &Shared, op: &str, q: Value, session: &str) -> Result<Value> {
    let mut w = shared.lock().map_err(|_| "工作区已锁定")?;
    if matches!(op, "service" | "profileMedia") && !session.is_empty() && w.generation == session {
        let api = w.cloud.clone().ok_or("需要登录云端账号")?;
        let db = w.db.as_ref().ok_or("请先登录")?;
        cloud::online(db)?;
        services::check_ids(db, &q)?;
        drop(w);
        let answer = if op == "profileMedia" {
            https::profile_media(&api, &q)
        } else {
            services::request(&api, &q)
        };
        let w = shared.lock().map_err(|_| "工作区已锁定")?;
        if w.generation != session {
            return Err("会话已切换".into());
        }
        if let Some(db) = w.db.as_ref() {
            if answer
                .as_ref()
                .is_err_and(|e| e.to_string() == https::EXPIRED)
                && w.cloud
                    .as_ref()
                    .is_some_and(|a| a.auth.token == api.auth.token)
            {
                db.execute("UPDATE cloud_state SET expired=1", [])?;
            }
            cloud::online(db)?;
        }
        return answer;
    }
    if w.generation == session
        && w.db.is_some()
        && (matches!(
            op,
            "sync"
                | "overview"
                | "equip"
                | "historyPreview"
                | "restoreHistory"
                | "erase"
                | "catalogEdit"
                | "tools"
                | "settle"
                | "copy"
                | "history"
                | "checkin"
                | "assistant"
                | "extensions"
        ) || op == "cache" && q["clear"] != true)
    {
        if let Some(api) = w.cloud.clone() {
            let gate = w.network.clone();
            let _guard = gate.try_lock().map_err(|_| "同步正在进行，请稍后重试")?;
            let dir = w.dir(w.account);
            drop(w);
            // Every network task owns a separate WAL connection scoped to the original account.
            let mut c = vault::reopen(&dir)?;
            return cloud::run(&mut c, &api, op, &q);
        }
    }
    w.run(op, q, session)
}
#[tauri::command]
async fn workspace(
    state: tauri::State<'_, Shared>,
    op: String,
    q: Value,
    session: String,
) -> std::result::Result<Value, String> {
    let shared = state.inner().clone();
    tauri::async_runtime::spawn_blocking(move || {
        dispatch(&shared, &op, q, &session).map_err(|e| {
            if e.is::<rusqlite::Error>() {
                "数据库操作失败，请检查磁盘空间、库版本和凭据".to_string()
            } else if e.is::<std::io::Error>() || e.is::<tempfile::PersistError>() {
                "文件读写失败，请确认位置和可用空间".to_string()
            } else {
                e.to_string()
            }
        })
    })
    .await
    .map_err(|_| "工作区任务中断".to_string())?
}

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            if let Some(win) = app.get_webview_window("main") {
                let _ = win.unminimize();
                let _ = win.set_focus();
            }
        }))
        .setup(|app| {
            let root = app.path().app_local_data_dir()?;
            std::fs::create_dir_all(&root)?;
            app.manage(Arc::new(Mutex::new(Workspace {
                root,
                ..Default::default()
            })));
            tauri::WebviewWindowBuilder::from_config(app, &app.config().app.windows[0])?
                .on_navigation(|u| {
                    u.scheme() == "http"
                        && u.host_str() == Some("tauri.localhost")
                        && matches!(u.path(), "/" | "/index.html")
                })
                .on_new_window(|_, _| tauri::webview::NewWindowResponse::Deny)
                .build()?;
            Ok(())
        })
        .register_uri_scheme_protocol("xwasset", |ctx, req| {
            let state = ctx.app_handle().state::<Shared>();
            let image = state.lock().ok().and_then(|w| {
                files::attachment(w.db.as_ref()?, req.uri().path().trim_start_matches('/')).ok()
            });
            let builder = tauri::http::Response::builder()
                .header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff");
            match image {
                Some((ext, bytes)) => builder
                    .header("Content-Type", format!("image/{ext}"))
                    .body(bytes)
                    .unwrap(),
                None => builder.status(404).body(vec![]).unwrap(),
            }
        })
        .invoke_handler(tauri::generate_handler![
            workspace, online::chat, updates::check_update, updates::install_update
        ])
        .run(tauri::generate_context!())
        .expect("栖迟启动失败");
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn cold_start_and_isolation() -> Result<()> {
        let tmp = tempfile::tempdir()?;
        let init = || Workspace {
            root: tmp.path().into(),
            ..Default::default()
        };
        let mut w = init();
        assert_eq!(w.run("resume", Value::Null, "")?, Value::Null);
        let token = w.run("login", json!({"account":1}), "")?["session"]
            .as_str()
            .unwrap()
            .to_owned();
        w.run("sync", Value::Null, &token)?;
        let mut n = w.run("get", json!({"id":1}), &token)?;
        n["fields"]["content"] = json!("断网重启，实验文，AI 助手 🌿 \"100%\" abc");
        w.run("online", json!({"online":false}), &token)?;
        w.run("save", n, &token)?;
        w.run(
            "prefs",
            json!({"upload":true,"dark":true,"brand":"#987654","background":"grid"}),
            &token,
        )?;
        drop(w);
        let mut w = init();
        let s = w.run("resume", Value::Null, "")?["session"]
            .as_str()
            .unwrap()
            .to_owned();
        assert!(w.run("sync", Value::Null, &s).is_err());
        let prefs = w.run("status", Value::Null, &s)?["prefs"].clone();
        assert_eq!(prefs["brand"], "#987654");
        assert_eq!(prefs["background"], "grid");
        assert_ne!(prefs["upload"], true);
        for term in ["文", "实验", "ai 助手", "🌿", "\"100%\"", "%", "ABC"] {
            assert_eq!(
                w.run("list", json!({"term":term}), &s)?[0]["id"],
                1,
                "{term}"
            );
        }
        w.run("logout", Value::Null, &s)?;
        assert_eq!(vault::session(tmp.path())?, 0);
        let next = w.run("login", json!({"account":2}), "")?["session"]
            .as_str()
            .unwrap()
            .to_owned();
        assert!(w.run("status", Value::Null, &s).is_err());
        assert_eq!(w.run("status", Value::Null, &next)?["pending"], 0);
        assert!(w.run("status", Value::Null, &next)?["prefs"]["brand"].is_null());
        Ok(())
    }
}
