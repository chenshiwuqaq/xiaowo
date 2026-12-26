-- Additive migration, run in application database (MySQL 5.7+).
CREATE TABLE IF NOT EXISTS mn_ext_release (
  id BIGINT NOT NULL AUTO_INCREMENT,
  author_id BIGINT NOT NULL,
  plugin_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  version VARCHAR(48) CHARACTER SET ascii NOT NULL,
  manifest MEDIUMTEXT NOT NULL,
  source MEDIUMTEXT NULL,
  published TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY(id),
  UNIQUE KEY uq_ext_version(author_id,plugin_key,version),
  KEY ix_catalog(published,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_ext_install (
  user_id BIGINT NOT NULL,
  author_id BIGINT NOT NULL,
  plugin_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  release_id BIGINT NOT NULL,
  grants_json TEXT NOT NULL,
  state_json MEDIUMTEXT NOT NULL,
  revision BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (user_id,author_id,plugin_key),
  UNIQUE KEY uq_ext_user_release(user_id,release_id),
  CONSTRAINT fk_ext_release FOREIGN KEY (release_id) REFERENCES mn_ext_release(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_ext_log (
  id BIGINT NOT NULL AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  tool VARCHAR(128) NOT NULL,
  status VARCHAR(24) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY(id),
  KEY ix_ext_log(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Likes, comments and cumulative installs are kept per plugin (author_id + plugin_key),
-- so they are shared by every version of the same plugin.
CREATE TABLE IF NOT EXISTS mn_ext_like (
  user_id BIGINT NOT NULL,
  author_id BIGINT NOT NULL,
  plugin_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id,author_id,plugin_key),
  KEY ix_ext_like_plugin (author_id,plugin_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_ext_comment (
  id BIGINT NOT NULL AUTO_INCREMENT,
  author_id BIGINT NOT NULL,
  plugin_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id BIGINT NOT NULL,
  user_name VARCHAR(50) NOT NULL,
  user_avatar VARCHAR(255) NULL,
  content VARCHAR(1000) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY(id),
  KEY ix_ext_comment_plugin (author_id,plugin_key,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_ext_use (
  user_id BIGINT NOT NULL,
  author_id BIGINT NOT NULL,
  plugin_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id,author_id,plugin_key),
  KEY ix_ext_use_plugin (author_id,plugin_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
