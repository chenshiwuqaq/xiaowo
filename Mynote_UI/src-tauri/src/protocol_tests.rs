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
