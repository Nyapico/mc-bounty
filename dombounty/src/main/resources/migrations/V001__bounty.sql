-- New dedicated schema only. Existing Mining/Fishing/Economy tables are never modified.
CREATE TABLE IF NOT EXISTS bounty_period (
 id CHAR(36) PRIMARY KEY, period_type VARCHAR(8) NOT NULL, start_utc DATETIME(3) NOT NULL, end_utc DATETIME(3) NOT NULL,
 kind VARCHAR(16) NOT NULL, biomes VARCHAR(512) NOT NULL, target INT NOT NULL, reward BIGINT NOT NULL,
 catalog_hash CHAR(64) NOT NULL, UNIQUE KEY period_identity(period_type,start_utc)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS bounty_world_epoch (
 world_uuid CHAR(36) PRIMARY KEY, server_uuid CHAR(36) NOT NULL, reset_epoch BIGINT NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT FALSE, not_before DATETIME(3) NOT NULL, receipt_run_key VARCHAR(128)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS bounty_source_receipt (
 server_uuid CHAR(36) NOT NULL, occurrence_uuid CHAR(36) NOT NULL, payload_hash CHAR(64) NOT NULL,
 player_uuid CHAR(36) NOT NULL, kind VARCHAR(16) NOT NULL, item_id VARCHAR(64) NOT NULL, quantity INT NOT NULL,
 world_uuid CHAR(36) NOT NULL, reset_epoch BIGINT NOT NULL, biome VARCHAR(96) NOT NULL, x INT NOT NULL,y INT NOT NULL,z INT NOT NULL,
 occurred_at DATETIME(3) NOT NULL, received_at DATETIME(3) NOT NULL, confirmed_at DATETIME(3), acquired_at DATETIME(3),
 status VARCHAR(16) NOT NULL, natural_key CHAR(64),
 PRIMARY KEY(server_uuid,occurrence_uuid), UNIQUE KEY natural_block(natural_key), KEY receipt_player(player_uuid), KEY receipt_status(server_uuid,status)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS bounty_progress (
 player_uuid CHAR(36) NOT NULL, objective_id CHAR(36) NOT NULL, biome VARCHAR(96) NOT NULL,
 count INT NOT NULL, PRIMARY KEY(player_uuid,objective_id,biome)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS bounty_claim (
 player_uuid CHAR(36) NOT NULL, objective_id CHAR(36) NOT NULL, claim_key VARCHAR(128) NOT NULL,
 amount BIGINT NOT NULL, attempt_server CHAR(36) NOT NULL, status VARCHAR(16) NOT NULL, started_at DATETIME(3) NOT NULL, paid_at DATETIME(3),
 provider VARCHAR(128), detail VARCHAR(128), PRIMARY KEY(player_uuid,objective_id), UNIQUE KEY unique_claim(claim_key)
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS bounty_reset_receipt (
 run_key VARCHAR(128) PRIMARY KEY, server_uuid CHAR(36) NOT NULL,payload_hash CHAR(64) NOT NULL,
 phase VARCHAR(16) NOT NULL, received_at DATETIME(3) NOT NULL
) ENGINE=InnoDB;
CREATE TABLE IF NOT EXISTS bounty_reconciliation (
 receipt_hash CHAR(64) PRIMARY KEY, case_key VARCHAR(160) NOT NULL, disposition VARCHAR(32) NOT NULL,
 actor VARCHAR(128) NOT NULL, evidence_sha256 CHAR(64) NOT NULL, provider_reference VARCHAR(128),
 recorded_at DATETIME(3) NOT NULL, applied_at DATETIME(3) NOT NULL
) ENGINE=InnoDB;
