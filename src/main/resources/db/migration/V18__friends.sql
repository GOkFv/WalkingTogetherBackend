-- V18: друзья. У каждого пользователя есть короткий код дружбы; friendship
-- хранит заявку/принятую дружбу, а канонический уникальный индекс не даёт
-- создать две встречные пары для одной и той же пары пользователей.
ALTER TABLE users ADD COLUMN friend_code VARCHAR(16);

UPDATE users
SET friend_code = 'WT-' || UPPER(SUBSTRING(MD5('wt-friend-' || id::text || '-' || clock_timestamp()::text) FOR 8));

ALTER TABLE users ALTER COLUMN friend_code SET NOT NULL;
CREATE UNIQUE INDEX users_friend_code_unique ON users (friend_code);

CREATE TABLE friendships (
    id           BIGSERIAL PRIMARY KEY,
    requester_id BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    addressee_id BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status       VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'ACCEPTED')),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    responded_at TIMESTAMPTZ,
    CONSTRAINT friendships_not_self CHECK (requester_id <> addressee_id),
    CONSTRAINT friendships_unique_direction UNIQUE (requester_id, addressee_id)
);

CREATE UNIQUE INDEX friendships_canonical_pair
    ON friendships (LEAST(requester_id, addressee_id), GREATEST(requester_id, addressee_id));
CREATE INDEX idx_friendships_addressee ON friendships (addressee_id, status);
