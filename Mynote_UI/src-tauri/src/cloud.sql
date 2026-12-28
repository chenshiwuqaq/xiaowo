-- Version 3 also supports migrating the original two demo workspaces.
CREATE TABLE IF NOT EXISTS cloud_state(
 id INTEGER PRIMARY KEY CHECK(id=1), protocol INTEGER DEFAULT -1, writable INTEGER DEFAULT 0,
 total INTEGER DEFAULT 0, catalog TEXT DEFAULT '{}', growth TEXT DEFAULT '{}',
 scan_max INTEGER, after_id INTEGER DEFAULT 0, complete INTEGER DEFAULT 0, expired INTEGER DEFAULT 0
);
INSERT OR IGNORE INTO cloud_state(id) VALUES(1);
CREATE TABLE IF NOT EXISTS legacy_seen(server_id INTEGER PRIMARY KEY, signature TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS copy_attempt(uid TEXT,rev INTEGER,server_id INTEGER,PRIMARY KEY(uid,rev));
CREATE TABLE IF NOT EXISTS asset_links(uid TEXT PRIMARY KEY, asset_uid TEXT UNIQUE NOT NULL,url TEXT);
CREATE TABLE IF NOT EXISTS scan_seen(uid TEXT PRIMARY KEY);
CREATE TABLE IF NOT EXISTS packets(op TEXT PRIMARY KEY, body TEXT NOT NULL);
CREATE TRIGGER IF NOT EXISTS removed AFTER DELETE ON notes BEGIN
 DELETE FROM notes_fts WHERE rowid=old.id;
END;
PRAGMA user_version=3;
