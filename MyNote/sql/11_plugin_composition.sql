-- Immutable plugin identity is distinct from the account-local execution ID.
CREATE TABLE IF NOT EXISTS mn_plugin_definition (
 kind CHAR(1) NOT NULL, row_id BIGINT NOT NULL, owner_id BIGINT NOT NULL,
 plugin_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 market_id BIGINT, derived_from VARCHAR(64), spec MEDIUMTEXT NOT NULL,
 PRIMARY KEY(kind,row_id), UNIQUE KEY uq_definition(owner_id,kind,plugin_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_plugin_grant (
 user_id BIGINT NOT NULL, consumer VARCHAR(64) CHARACTER SET ascii NOT NULL,
 source_id VARCHAR(64) CHARACTER SET ascii NOT NULL, tool_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 field_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, policy CHAR(64) NOT NULL,
 PRIMARY KEY(user_id,consumer,source_id,tool_key,field_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_plugin_result (
 user_id BIGINT NOT NULL, note_id BIGINT NOT NULL,
 plugin_id VARCHAR(64) CHARACTER SET ascii NOT NULL, tool_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 field_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 scope_hash CHAR(64) NOT NULL, value_json MEDIUMTEXT NOT NULL, run_id BIGINT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,note_id,plugin_id,tool_key,field_key,scope_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_plugin_run (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, tool VARCHAR(160) NOT NULL,
 status VARCHAR(24) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mn_plugin_connection (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, name VARCHAR(100) NOT NULL,
 endpoint VARCHAR(512) NOT NULL, KEY ix_connection(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS mn_plugin_binding (
 user_id BIGINT NOT NULL, release_id BIGINT NOT NULL, connection_id BIGINT,
 enabled TINYINT(1) NOT NULL DEFAULT 1, PRIMARY KEY(user_id,release_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Private per-account argument bindings. Never included in release definitions.
CREATE TABLE IF NOT EXISTS mn_plugin_argument (
 user_id BIGINT NOT NULL, plugin_id VARCHAR(64) CHARACTER SET ascii NOT NULL,
 tool_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, spec MEDIUMTEXT NOT NULL,
 PRIMARY KEY(user_id,plugin_id,tool_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
