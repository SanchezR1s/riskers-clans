-- Flan claim sharing (Round 6): one row per claim the OWNER chose to share with their clan, per server (claims are per server).
-- No FK: rows of a clan the owner left, or of a disbanded clan, are dropped by the node (orphan sweep) and ignored by the access check anyway.
CREATE TABLE IF NOT EXISTS clan_shared_claims (
  server_id VARCHAR(48) NOT NULL,
  claim_id CHAR(36) NOT NULL,
  owner_uuid CHAR(36) NOT NULL,
  clan_id BIGINT NOT NULL,
  dimension VARCHAR(96) NOT NULL DEFAULT '',
  label VARCHAR(96) NOT NULL DEFAULT '',
  created_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (server_id, claim_id),
  KEY ix_shared_owner (owner_uuid),
  KEY ix_shared_clan (clan_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
