-- Never inherit the pre-inventory switch from a preview workspace.
UPDATE workspace SET prefs=json_set(prefs,'$.upload',json('false'));
UPDATE workspace SET prefs=json_set(prefs,'$.font',CASE json_extract(prefs,'$.font')
 WHEN 'SimSun' THEN 'serif' WHEN 'Ma Shan Zheng' THEN 'mashan' ELSE 'xiaowei' END)
 WHERE json_extract(prefs,'$.font') IN ('SimSun','Ma Shan Zheng','ZCOOL XiaoWei');
CREATE TABLE IF NOT EXISTS migrated_uid(old TEXT PRIMARY KEY, uid TEXT UNIQUE NOT NULL);
CREATE TABLE IF NOT EXISTS home_cache(id INTEGER PRIMARY KEY CHECK(id=1), stats TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS sync_issue(uid TEXT PRIMARY KEY, kind TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS confirmed(uid TEXT PRIMARY KEY, rev INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS legacy_missing(server_id INTEGER PRIMARY KEY);
CREATE TABLE IF NOT EXISTS held_events(op TEXT PRIMARY KEY, uid TEXT NOT NULL, body TEXT NOT NULL, count INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS inbox_note ON inbox(uid);
CREATE INDEX IF NOT EXISTS asset_url ON asset_links(url);
CREATE VIEW IF NOT EXISTS sync_info AS
SELECT n.id,n.uid,n.rev,n.title,
 CASE
  WHEN m.server_id IS NOT NULL OR (l.server_id IS NOT NULL AND s.protocol=1 AND s.scan_max IS NULL) THEN 'missing'
  WHEN k.uid IS NOT NULL THEN 'conflict'
  WHEN EXISTS(SELECT 1 FROM inbox i WHERE i.uid=n.uid) THEN 'incoming'
  WHEN o.uid IS NULL THEN CASE WHEN a.rev=n.rev THEN 'confirmed' ELSE 'downloaded' END
  WHEN e.kind IS NOT NULL THEN e.kind
  WHEN o.op IS NOT NULL THEN 'retry'
  WHEN json_extract(n.fields,'$.deleted') THEN 'trash'
  WHEN n.server_id IS NULL THEN 'create'
  WHEN json_extract(n.base,'$.deleted') THEN 'restore'
  ELSE 'edit'
 END AS kind,
 o.uid IS NOT NULL AS queued,
 (SELECT group_concat(CAST(c.rev AS TEXT)||'→'||coalesce(c.server_id,'待核对'),'、')
  FROM copy_attempt c WHERE c.uid=n.uid) AS copies
FROM notes n CROSS JOIN cloud_state s
LEFT JOIN outbox o ON n.uid=o.uid LEFT JOIN conflicts k ON n.uid=k.uid
LEFT JOIN legacy_seen l ON l.server_id=n.server_id LEFT JOIN legacy_missing m ON m.server_id=n.server_id
LEFT JOIN sync_issue e ON e.uid=n.uid LEFT JOIN confirmed a ON a.uid=n.uid;
PRAGMA user_version=4;
