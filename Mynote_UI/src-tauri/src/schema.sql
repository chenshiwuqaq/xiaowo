CREATE TABLE workspace(id INTEGER PRIMARY KEY CHECK(id=1), device TEXT NOT NULL, cursor INTEGER DEFAULT 0, online INTEGER DEFAULT 1, prefs TEXT DEFAULT '{}', last_sync INTEGER DEFAULT 0);
CREATE TABLE notes(id INTEGER PRIMARY KEY, uid TEXT UNIQUE NOT NULL, server_id INTEGER UNIQUE,
 fields TEXT NOT NULL, base TEXT, rev INTEGER NOT NULL, cloud INTEGER NOT NULL, modified INTEGER NOT NULL,
 title TEXT GENERATED ALWAYS AS (json_extract(fields,'$.title')) VIRTUAL,
 content TEXT GENERATED ALWAYS AS (json_extract(fields,'$.content')) VIRTUAL);
CREATE VIRTUAL TABLE notes_fts USING fts5(title,content,tokenize='trigram');
CREATE TRIGGER added AFTER INSERT ON notes BEGIN
 INSERT INTO notes_fts(rowid,title,content) VALUES(new.id,new.title,new.content);
END;
CREATE TRIGGER edited AFTER UPDATE OF fields ON notes BEGIN
 DELETE FROM notes_fts WHERE rowid=old.id;
 INSERT INTO notes_fts(rowid,title,content) VALUES(new.id,new.title,new.content);
END;
CREATE TABLE outbox(uid TEXT PRIMARY KEY REFERENCES notes(uid), op TEXT UNIQUE, frozen TEXT, version INTEGER, expected INTEGER);
CREATE TABLE inbox(seq INTEGER PRIMARY KEY, uid TEXT, version INTEGER, fields TEXT, server_id INTEGER);
CREATE TABLE conflicts(uid TEXT PRIMARY KEY, remote TEXT, version INTEGER, choices TEXT DEFAULT '[]');
CREATE TABLE recovery(uid TEXT, local TEXT, base TEXT, remote TEXT, created INTEGER);
CREATE TABLE assets(uid TEXT PRIMARY KEY, kind TEXT NOT NULL, bytes BLOB NOT NULL, original INTEGER NOT NULL);
CREATE TABLE writing_events(id TEXT PRIMARY KEY,uid TEXT,rev INTEGER,day TEXT,source TEXT,prior TEXT,after TEXT);
-- 内测模拟端与本机笔记分表，队列发送与回执确认分两次提交。
CREATE TABLE mock_notes(id INTEGER PRIMARY KEY, uid TEXT UNIQUE, version INTEGER, fields TEXT);
CREATE TABLE mock_changes(seq INTEGER PRIMARY KEY, uid TEXT);
CREATE TABLE mock_receipts(op TEXT PRIMARY KEY, uid TEXT, version INTEGER);
CREATE TABLE mock_days(day TEXT PRIMARY KEY, words INTEGER, xp INTEGER);
CREATE TABLE mock_assets(uid TEXT PRIMARY KEY, kind TEXT, bytes BLOB);
PRAGMA user_version=1;
