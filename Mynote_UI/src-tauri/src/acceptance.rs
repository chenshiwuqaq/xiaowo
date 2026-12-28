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
    c.execute_batch("PRAGMA user_version=5;")?;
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
    println!("index {:?}", start.elapsed());
    drop(c);
    let start = Instant::now();
    let mut c = vault::open(dir.path())?;
    let mut n = store::get(&c, 1)?;
    println!("open and read {:?}", start.elapsed());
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
