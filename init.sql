-- ---------------------------------------------------------------------------
-- User registry. The points service does NOT manage the user lifecycle:
-- provisioning is out of scope and handled here by seeding. A user must exist
-- in this table to receive points (POST /points 404s otherwise), which prevents
-- a typo'd userId from creating an orphan balance. DELETE /points/{userId}
-- clears a user's points but leaves this registry row intact, so the user stays
-- provisioned and can earn again.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS app_user (
    user_id    VARCHAR(64) PRIMARY KEY,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- Immutable ledger: one row per points event.
CREATE TABLE IF NOT EXISTS user_point_record (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id    VARCHAR(64)  NOT NULL,
    amount     INT          NOT NULL,
    reason     VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_record_user FOREIGN KEY (user_id) REFERENCES app_user (user_id)
);

-- Running total per user (derived: SUM of records). Created lazily on first Add.
CREATE TABLE IF NOT EXISTS user_total_points (
    user_id      VARCHAR(64) PRIMARY KEY,
    total_points BIGINT      NOT NULL DEFAULT 0,
    updated_at   TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_total_user FOREIGN KEY (user_id) REFERENCES app_user (user_id)
);

-- Backs the leaderboard rebuild query (ORDER BY total_points DESC LIMIT N).
CREATE INDEX idx_user_total_points_total ON user_total_points (total_points);

-- ---------------------------------------------------------------------------
-- Seed users. user_001..user_020 are provisioned so the API and the Postman
-- collection have valid targets. 20 (rather than a smaller handful) so each
-- Postman suite gets isolated users and the leaderboard top-10 cap test can use
-- more than 10 distinct users. Idempotent on re-run.
-- ---------------------------------------------------------------------------
INSERT INTO app_user (user_id) VALUES
    ('user_001'), ('user_002'), ('user_003'), ('user_004'), ('user_005'),
    ('user_006'), ('user_007'), ('user_008'), ('user_009'), ('user_010'),
    ('user_011'), ('user_012'), ('user_013'), ('user_014'), ('user_015'),
    ('user_016'), ('user_017'), ('user_018'), ('user_019'), ('user_020')
ON DUPLICATE KEY UPDATE user_id = user_id;
