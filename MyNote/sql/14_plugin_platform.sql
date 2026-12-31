-- Additive. Credentials and external data never enter these tables.
CREATE TABLE IF NOT EXISTS mn_ext_v2_install (
  install_id CHAR(36) NOT NULL,
  user_id BIGINT NOT NULL,
  plugin_id CHAR(36) NOT NULL,
  release_id BIGINT NOT NULL,
  digest CHAR(64) NOT NULL,
  granted_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (install_id),
  UNIQUE KEY uq_v2_owner(user_id,plugin_id),
  UNIQUE KEY uq_v2_release(user_id,release_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_ext_v2_write (
  install_id CHAR(36) NOT NULL,
  operation_id CHAR(36) NOT NULL,
  request_digest CHAR(64) NOT NULL,
  source_digest CHAR(64) NOT NULL,
  note_id BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (install_id,operation_id),
  KEY ix_v2_source(install_id,source_digest,created_at),
  CONSTRAINT fk_v2_write FOREIGN KEY (install_id) REFERENCES mn_ext_v2_install(install_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
