-- RiskersClans schema V001 (design section 4). ADDITIVE and IDEMPOTENT: every statement is IF NOT EXISTS.
-- Conventions: epoch SECONDS in DB time; 0 = never or unset; every column NOT NULL (UNIQUE keys must not contain NULL in InnoDB).
-- Renamed vs the design to dodge reserved words: at -> ts, until -> until_ts, key/value -> setting_key/setting_value, text -> body.

CREATE TABLE IF NOT EXISTS clans (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(32) NOT NULL,
  name_key VARCHAR(64) NOT NULL,
  tag_text VARCHAR(16) NOT NULL DEFAULT '',
  tag_key VARCHAR(32) NOT NULL,
  tag_spec LONGTEXT NOT NULL,
  tag_render LONGTEXT NOT NULL,
  state ENUM('ACTIVE','GRACE','FROZEN','DISBANDED') NOT NULL DEFAULT 'ACTIVE',
  unpaid_weeks TINYINT NOT NULL DEFAULT 0,
  last_unpaid_week INT NOT NULL DEFAULT 0,
  tax_paid_week INT NOT NULL DEFAULT 0,
  debt BIGINT NOT NULL DEFAULT 0,
  level TINYINT NOT NULL DEFAULT 1,
  xp BIGINT NOT NULL DEFAULT 0,
  xp_applied_week INT NOT NULL DEFAULT 0,
  bank_dep BIGINT NOT NULL DEFAULT 0,
  bank_prize BIGINT NOT NULL DEFAULT 0,
  leader_uuid CHAR(36) NOT NULL,
  leader_tier TINYINT NOT NULL DEFAULT 0,
  tier_grace_until BIGINT NOT NULL DEFAULT 0,
  selected_by_rank VARCHAR(16) NOT NULL DEFAULT '',
  recruiting ENUM('OPEN','REQUEST','CLOSED') NOT NULL DEFAULT 'REQUEST',
  motto VARCHAR(48) NOT NULL DEFAULT '',
  streak INT NOT NULL DEFAULT 0,
  best_streak INT NOT NULL DEFAULT 0,
  weekly_effect VARCHAR(32) NOT NULL DEFAULT '',
  weekly_effect_until BIGINT NOT NULL DEFAULT 0,
  tag_changed_at BIGINT NOT NULL DEFAULT 0,
  leader_changed_at BIGINT NOT NULL DEFAULT 0,
  leader_xfer_until BIGINT NOT NULL DEFAULT 0,
  dissolve_requested_at BIGINT NOT NULL DEFAULT 0,
  tax_holiday_until BIGINT NOT NULL DEFAULT 0,
  tax_pause_used_at BIGINT NOT NULL DEFAULT 0,
  created_at BIGINT NOT NULL DEFAULT 0,
  frozen_at BIGINT NOT NULL DEFAULT 0,
  disbanded_at BIGINT NOT NULL DEFAULT 0,
  version BIGINT NOT NULL DEFAULT 1,
  UNIQUE KEY uq_clans_name_key (name_key),
  UNIQUE KEY uq_clans_tag_key (tag_key),
  KEY ix_clans_state (state),
  CONSTRAINT ck_clans_bank_dep CHECK (bank_dep >= 0),
  CONSTRAINT ck_clans_bank_prize CHECK (bank_prize >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_members (
  uuid CHAR(36) NOT NULL PRIMARY KEY,
  clan_id BIGINT NOT NULL,
  role ENUM('LEADER','OFFICER','MEMBER') NOT NULL DEFAULT 'MEMBER',
  joined_at BIGINT NOT NULL DEFAULT 0,
  last_seen BIGINT NOT NULL DEFAULT 0,
  name_cache VARCHAR(16) NOT NULL DEFAULT '',
  online_mode TINYINT(1) NOT NULL DEFAULT 1,
  playtime_s BIGINT NOT NULL DEFAULT 0,
  KEY ix_members_clan (clan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_players (
  uuid CHAR(36) NOT NULL PRIMARY KEY,
  name_cache VARCHAR(16) NOT NULL DEFAULT '',
  online_mode TINYINT(1) NOT NULL DEFAULT 1,
  playtime_s BIGINT NOT NULL DEFAULT 0,
  last_seen BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_cooldowns (
  uuid CHAR(36) NOT NULL,
  kind ENUM('LEAVE','CREATE_AFTER_DISBAND','REINVITE_AFTER_KICK') NOT NULL,
  clan_id BIGINT NOT NULL DEFAULT 0,
  until_ts BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (uuid, kind, clan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_invites (
  clan_id BIGINT NOT NULL,
  uuid CHAR(36) NOT NULL,
  by_uuid CHAR(36) NOT NULL,
  expires_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (clan_id, uuid),
  KEY ix_invites_uuid (uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_requests (
  clan_id BIGINT NOT NULL,
  uuid CHAR(36) NOT NULL,
  msg VARCHAR(96) NOT NULL DEFAULT '',
  expires_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (clan_id, uuid),
  KEY ix_requests_uuid (uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_events (
  seq BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  clan_id BIGINT NOT NULL,
  kind ENUM('CLAN','MEMBERS','STATE','TAG','SETTINGS','PROGRESS','MISSIONS','BANK') NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  ts BIGINT NOT NULL DEFAULT 0,
  KEY ix_events_ts (ts)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_meta (
  meta_key VARCHAR(48) NOT NULL PRIMARY KEY,
  meta_value VARCHAR(255) NOT NULL DEFAULT ''
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_ledger (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  op_id VARCHAR(64) NOT NULL,
  idem_key VARCHAR(96) NOT NULL,
  clan_id BIGINT NOT NULL,
  uuid CHAR(36) NOT NULL DEFAULT '',
  kind ENUM('DEPOSIT','CREATE','TAX','TAX_MISSED','LEVELUP','TAGBUY','PRIZE','ADMIN','REFUND') NOT NULL,
  amount BIGINT NOT NULL DEFAULT 0,
  state ENUM('PENDING','APPLIED','ABORTED','NEEDS_REVIEW') NOT NULL DEFAULT 'PENDING',
  step TINYINT NOT NULL DEFAULT 0,
  audit_flag VARCHAR(32) NOT NULL DEFAULT '',
  week_id INT NOT NULL DEFAULT 0,
  slot SMALLINT NOT NULL DEFAULT 0,
  node VARCHAR(24) NOT NULL DEFAULT '',
  ts BIGINT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_ledger_op (op_id),
  UNIQUE KEY uq_ledger_idem (idem_key),
  KEY ix_ledger_clan (clan_id),
  KEY ix_ledger_pending (state, node, ts)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_weeks (
  week_id INT NOT NULL PRIMARY KEY,
  mission_set LONGTEXT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
  opened_at BIGINT NOT NULL DEFAULT 0,
  closed_at BIGINT NOT NULL DEFAULT 0,
  sealed_at BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_week_clan (
  week_id INT NOT NULL,
  clan_id BIGINT NOT NULL,
  division ENUM('BRONZE','SILVER','GOLD') NOT NULL DEFAULT 'BRONZE',
  member_snapshot_n INT NOT NULL DEFAULT 0,
  tax_due BIGINT NOT NULL DEFAULT 0,
  score DOUBLE NOT NULL DEFAULT 0,
  rank_pos INT NOT NULL DEFAULT 0,
  rival_id BIGINT NOT NULL DEFAULT 0,
  result_json LONGTEXT NOT NULL,
  PRIMARY KEY (week_id, clan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_week_mission (
  clan_id BIGINT NOT NULL,
  week_id INT NOT NULL,
  slot SMALLINT NOT NULL,
  type VARCHAR(24) NOT NULL,
  target BIGINT NOT NULL DEFAULT 0,
  progress BIGINT NOT NULL DEFAULT 0,
  points_per_unit INT NOT NULL DEFAULT 1,
  PRIMARY KEY (clan_id, week_id, slot)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_week_member (
  clan_id BIGINT NOT NULL,
  week_id INT NOT NULL,
  uuid CHAR(36) NOT NULL,
  points BIGINT NOT NULL DEFAULT 0,
  points_by_type LONGTEXT NOT NULL,
  quota_met TINYINT(1) NOT NULL DEFAULT 0,
  eligible TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (clan_id, week_id, uuid),
  UNIQUE KEY uq_week_member_once (week_id, uuid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_progress_batches (
  node VARCHAR(24) NOT NULL,
  boot_id CHAR(36) NOT NULL,
  batch_seq BIGINT NOT NULL,
  ts BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (node, boot_id, batch_seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_event_dedup (
  week_id INT NOT NULL,
  kind VARCHAR(24) NOT NULL,
  key_hash BINARY(16) NOT NULL,
  PRIMARY KEY (week_id, kind, key_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_prizes (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  clan_id BIGINT NOT NULL,
  week_id INT NOT NULL,
  uuid CHAR(36) NOT NULL,
  kind VARCHAR(32) NOT NULL,
  payload LONGTEXT NOT NULL,
  state ENUM('PENDING','SENDING','SENT','DEFERRED','UNCERTAIN','HELD','FAILED') NOT NULL DEFAULT 'PENDING',
  step TINYINT NOT NULL DEFAULT 0,
  node VARCHAR(24) NOT NULL DEFAULT '',
  lease_until BIGINT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_prizes_once (clan_id, week_id, kind, uuid),
  KEY ix_prizes_state (state, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_jobs (
  week_id INT NOT NULL,
  step INT NOT NULL,
  owner_node VARCHAR(24) NOT NULL DEFAULT '',
  owner_epoch BIGINT NOT NULL DEFAULT 0,
  lease_until BIGINT NOT NULL DEFAULT 0,
  state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  PRIMARY KEY (week_id, step)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_settings (
  setting_key VARCHAR(48) NOT NULL PRIMARY KEY,
  setting_value TEXT NOT NULL,
  version BIGINT NOT NULL DEFAULT 1,
  KEY ix_settings_version (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_notices (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  clan_id BIGINT NOT NULL DEFAULT 0,
  uuid CHAR(36) NOT NULL,
  body VARCHAR(256) NOT NULL,
  created_at BIGINT NOT NULL DEFAULT 0,
  read_at BIGINT NOT NULL DEFAULT 0,
  KEY ix_notices_uuid (uuid, read_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_name_reservations (
  name_key VARCHAR(64) NOT NULL,
  tag_key VARCHAR(32) NOT NULL,
  clan_id BIGINT NOT NULL,
  uuid CHAR(36) NOT NULL,
  until_ts BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (name_key),
  UNIQUE KEY uq_reservation_tag (tag_key),
  KEY ix_reservation_until (until_ts)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_bans (
  uuid CHAR(36) NOT NULL,
  clan_id BIGINT NOT NULL DEFAULT 0,
  until_ts BIGINT NOT NULL DEFAULT 0,
  reason VARCHAR(128) NOT NULL DEFAULT '',
  PRIMARY KEY (uuid, clan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_audit (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  ts BIGINT NOT NULL DEFAULT 0,
  node VARCHAR(24) NOT NULL DEFAULT '',
  actor_uuid CHAR(36) NOT NULL DEFAULT '',
  actor_kind ENUM('PLAYER','ADMIN','SYSTEM') NOT NULL DEFAULT 'SYSTEM',
  clan_id BIGINT NOT NULL DEFAULT 0,
  action VARCHAR(48) NOT NULL,
  detail_json LONGTEXT NOT NULL,
  KEY ix_audit_clan (clan_id, ts),
  KEY ix_audit_ts (ts)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clan_nodes (
  node VARCHAR(24) NOT NULL PRIMARY KEY,
  version VARCHAR(24) NOT NULL DEFAULT '',
  schema_version INT NOT NULL DEFAULT 0,
  config_hash CHAR(16) NOT NULL DEFAULT '',
  last_seen BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
