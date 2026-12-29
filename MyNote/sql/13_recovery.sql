-- 原账号可登录后补设密保。旧会话版本为 0，首次成功重置后失效。
ALTER TABLE mn_user
  ADD recovery_question VARCHAR(80) NULL,
  ADD recovery_hash VARCHAR(100) NULL,
  ADD recovery_attempts INT NOT NULL DEFAULT 0,
  ADD recovery_until DATETIME NULL,
  ADD session_version BIGINT NOT NULL DEFAULT 0;
