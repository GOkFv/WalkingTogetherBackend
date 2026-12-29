-- V29: серверный inbox уведомлений (надёжная in-app доставка без push).
-- Persist happens before any RuStore push checks, so rows exist even when push
-- is disabled or the user has no registered device token.
CREATE TABLE server_notifications (
    id           BIGSERIAL PRIMARY KEY,
    user_id      BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    type         VARCHAR(32)  NOT NULL
        CONSTRAINT server_notifications_type_check CHECK (type IN (
            'DIRECT_MESSAGE', 'ROUTE_UPDATED', 'ROUTE_CANCELLED', 'ROUTE_INVITE',
            'USER_JOINED', 'USER_LEFT'
        )),
    title        VARCHAR(200) NOT NULL,
    body         TEXT         NOT NULL,
    actor_id     BIGINT REFERENCES users (id) ON DELETE SET NULL,
    actor_name   VARCHAR(120),
    route_id     BIGINT,
    route_title  VARCHAR(120),
    invite_code  VARCHAR(32),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    read_at      TIMESTAMPTZ
);

-- Polling cursor: items of one user with id > afterId, ascending.
CREATE INDEX idx_server_notifications_user_id ON server_notifications (user_id, id);
-- Unread/latest lookups per user.
CREATE INDEX idx_server_notifications_user_read ON server_notifications (user_id, read_at);
