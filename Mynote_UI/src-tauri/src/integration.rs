use crate::*;
#[test]
#[ignore = "Only run with the isolated HTTPS account, never with a user's account"]
fn live_https_session() -> Result<()> {
    let tmp = tempfile::tempdir()?;
    let open = || {
        Arc::new(Mutex::new(Workspace {
            root: tmp.path().into(),
            ..Default::default()
        }))
    };
    let mut credentials = https::integration::account()?;
    credentials["account"] = json!(3);
    let w = open();
    let login = dispatch(&w, "login", credentials.clone(), "")?;
    let session = login["session"].as_str().unwrap();
    assert!(login["token"].is_null());
    let api = w.lock().unwrap().cloud.clone().unwrap();
    assert!(std::fs::read(tmp.path().join("session"))?
        .windows(api.auth.token.len())
        .all(|win| win != api.auth.token.as_bytes()));
    let result = dispatch(&w, "sync", json!({}), session)?;
    assert_eq!(result, json!([]));
    let status = dispatch(&w, "status", json!({}), session)?;
    assert!(status["complete"] == true && status["downloaded"] == status["total"]);
    assert_eq!(status["protocol"], 0);
    let notes = dispatch(&w, "list", json!({"term":"春日实验记录"}), session)?;
    let row = notes
        .as_array()
        .unwrap()
        .iter()
        .find(|row| row["title"] == "Windows 联调 · 春日实验记录")
        .ok_or("测试笔记缺失")?;
    let id = json!({"id":row["id"]});
    let mut note = dispatch(&w, "get", id.clone(), session)?;
    let sid = note["serverId"].as_i64().unwrap();
    let before = note["fields"]["content"].clone();
    assert!(dispatch(&w, "history", id.clone(), session)?.is_array());
    dispatch(&w, "online", json!({"online":false}), session)?;
    note["fields"]["content"] = json!("离线联调新稿 🌿");
    let draft = dispatch(&w, "save", note, session)?;
    drop(w);
    let w = open();
    let resumed = dispatch(&w, "resume", json!({}), "")?;
    let s = resumed["session"].as_str().unwrap();
    assert!(dispatch(&w, "sync", json!({}), s).is_err());
    assert_eq!(
        dispatch(&w, "get", id.clone(), s)?["fields"],
        draft["fields"]
    );
    assert_eq!(
        dispatch(&w, "list", json!({"term":"联调新稿"}), s)?[0]["id"],
        id["id"]
    );
    assert_eq!(api.get(&format!("/note/{sid}"))?["content"], before);
    assert!(dispatch(&w, "assistant", json!({}), s).is_err());
    println!("HTTPS full download, history, offline restart, search, encrypted session OK");
    dispatch(&w, "online", json!({"online":true}), s)?;
    w.lock().unwrap().cloud.as_mut().unwrap().auth.token.clear();
    assert!(dispatch(&w, "sync", json!({}), s).is_err());
    assert_eq!(dispatch(&w, "status", json!({}), s)?["expired"], true);
    dispatch(&w, "reauth", credentials, s)?;
    assert!(dispatch(&w, "assistant", json!({}), s)?["configured"].is_boolean());
    assert!(dispatch(&w, "extensions", json!({}), s)?.is_array());
    println!("AI status and extension catalog OK");
    let list = api.get("/note/list")?;
    if !list
        .as_array()
        .unwrap()
        .iter()
        .any(|v| v["title"] == "副本 · Windows 联调 · 春日实验记录")
    {
        let created = dispatch(&w, "copy", draft.clone(), s)?;
        assert!(dispatch(&w, "copy", draft.clone(), s).is_err());
        let key = created.as_str().unwrap();
        assert_eq!(
            api.get(&format!("/note/{key}"))?["content"],
            draft["fields"]["content"]
        );
        println!("explicit cloud copy and duplicate guard OK");
    }
    let updated = json!({"title":"Windows 联调 · 春日实验记录","content":format!("网页联调修改 {}",now()),"snapshot":true,"folderId":0,"noteType":1});
    api.send(api.request("PUT", &format!("/note/{sid}"))?.json(&updated))?;
    let conflicts = dispatch(&w, "sync", json!({"full":true}), s)?;
    assert!(conflicts.as_array().unwrap().contains(&id["id"]));
    let n = dispatch(&w, "get", id.clone(), s)?;
    assert_eq!(n["remote"]["content"], updated["content"]);
    assert_eq!(n["fields"]["content"], draft["fields"]["content"]);
    assert_eq!(n["base"]["content"], before);
    dispatch(&w, "logout", json!({}), s)?;
    assert!(dispatch(&w, "get", id, s).is_err());
    assert!(dispatch(&w, "resume", json!({}), "")?.is_null());
    println!("expired token, reauthentication, remote edit, three versions and logout OK");
    Ok(())
}
