-- V12: базовая безопасность UGC — блокировки пользователей и жалобы на контент.
CREATE TABLE user_blocks (
    blocker_id BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    blocked_id BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (blocker_id, blocked_id),
    CHECK (blocker_id <> blocked_id)
);

CREATE INDEX idx_user_blocks_blocked ON user_blocks (blocked_id);

CREATE TABLE content_reports (
    id          BIGSERIAL   PRIMARY KEY,
    reporter_id BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    target_type VARCHAR(16) NOT NULL CHECK (target_type IN ('ROUTE', 'USER')),
    target_id   BIGINT      NOT NULL,
    reason      VARCHAR(32) NOT NULL CHECK (reason IN ('SPAM', 'ABUSE', 'FAKE', 'OTHER')),
    comment     VARCHAR(500),
    status      VARCHAR(16) NOT NULL DEFAULT 'OPEN'
                CHECK (status IN ('OPEN', 'REVIEWED', 'DISMISSED', 'ACTIONED')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_content_reports_target ON content_reports (target_type, target_id, status);
