-- MySQL 5.7，先备份并暂停笔记写入。一次性增量迁移，不能重跑初始化脚本。
ALTER TABLE mn_note ADD COLUMN note_uid CHAR(36) NULL, ADD COLUMN revision BIGINT NOT NULL DEFAULT 1;
DELIMITER //
CREATE PROCEDURE mn_backfill_note_uid()
BEGIN
  DECLARE affected INT DEFAULT 1;
  WHILE affected > 0 DO
    UPDATE mn_note SET note_uid=UUID(), update_time=update_time WHERE note_uid IS NULL ORDER BY id LIMIT 500;
    SET affected=ROW_COUNT();
    COMMIT;
  END WHILE;
  IF EXISTS (SELECT note_uid FROM mn_note GROUP BY note_uid HAVING count(*)>1 OR note_uid IS NULL) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='note_uid validation failed';
  END IF;
END//
DELIMITER ;
CALL mn_backfill_note_uid();
DROP PROCEDURE mn_backfill_note_uid;
ALTER TABLE mn_note MODIFY note_uid CHAR(36) NOT NULL, ADD UNIQUE KEY uk_note_uid(note_uid);
CREATE TABLE mn_sync_state(user_id BIGINT PRIMARY KEY, seq BIGINT NOT NULL, floor_seq BIGINT NOT NULL,
  strict_mode BIT NOT NULL DEFAULT b'0', authorized DATE NULL) ENGINE=InnoDB;
CREATE TABLE mn_sync_change(user_id BIGINT NOT NULL,seq BIGINT NOT NULL,note_uid CHAR(36),revision BIGINT NOT NULL,
  kind VARCHAR(24) NOT NULL,op_id CHAR(36), PRIMARY KEY(user_id,seq), KEY by_note(user_id,note_uid,seq)) ENGINE=InnoDB;
CREATE TABLE mn_sync_receipt(user_id BIGINT NOT NULL,op_id CHAR(36) NOT NULL,digest CHAR(64) NOT NULL,
  note_uid CHAR(36) NOT NULL,server_id BIGINT NOT NULL,revision BIGINT NOT NULL,seq BIGINT NOT NULL,
  settlement VARCHAR(16) NOT NULL,baseline_digest CHAR(64) NOT NULL,
  PRIMARY KEY(user_id,op_id)) ENGINE=InnoDB;
CREATE TABLE mn_writing_day(user_id BIGINT NOT NULL,write_day DATE NOT NULL,words BIGINT NOT NULL,xp INT NOT NULL,
  PRIMARY KEY(user_id,write_day)) ENGINE=InnoDB;
CREATE TABLE mn_writing_event(user_id BIGINT NOT NULL,event_id CHAR(36) NOT NULL,note_uid CHAR(36) NOT NULL,
  write_day DATE NOT NULL,words INT NOT NULL,PRIMARY KEY(user_id,event_id)) ENGINE=InnoDB;
CREATE TABLE mn_sync_asset(user_id BIGINT NOT NULL,asset_uid CHAR(36) NOT NULL,url VARCHAR(255) NOT NULL,
  sha256 CHAR(64) NOT NULL,byte_count BIGINT NOT NULL,PRIMARY KEY(user_id,asset_uid)) ENGINE=InnoDB;
-- 成长记录首次写入时延用用户 JSON 中当日已经发放的进度。严格校验需单独按账号启用。
