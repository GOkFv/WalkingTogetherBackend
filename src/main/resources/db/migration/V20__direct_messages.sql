-- V20: личные сообщения между друзьями.
CREATE TABLE direct_messages (
    id           BIGSERIAL PRIMARY KEY,
    sender_id    BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    recipient_id BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    body         VARCHAR(2000) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    read_at      TIMESTAMPTZ,
    CONSTRAINT direct_messages_not_self CHECK (sender_id <> recipient_id)
);

CREATE INDEX idx_direct_messages_pair
    ON direct_messages (LEAST(sender_id, recipient_id), GREATEST(sender_id, recipient_id), id);
CREATE INDEX idx_direct_messages_recipient_unread
    ON direct_messages (recipient_id) WHERE read_at IS NULL;
