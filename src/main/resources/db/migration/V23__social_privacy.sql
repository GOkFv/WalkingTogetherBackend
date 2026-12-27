-- V23: подписки и настройки видимости полей профиля.
CREATE TABLE user_follows (
    follower_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    followee_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (follower_id, followee_id),
    CHECK (follower_id <> followee_id)
);
CREATE INDEX idx_user_follows_followee ON user_follows (followee_id);

CREATE TABLE user_privacy_settings (
    user_id       BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    avatar        VARCHAR(16) NOT NULL DEFAULT 'EVERYONE',
    bio           VARCHAR(16) NOT NULL DEFAULT 'FRIENDS',
    gender        VARCHAR(16) NOT NULL DEFAULT 'FRIENDS',
    age           VARCHAR(16) NOT NULL DEFAULT 'FRIENDS',
    zodiac        VARCHAR(16) NOT NULL DEFAULT 'FRIENDS',
    interests     VARCHAR(16) NOT NULL DEFAULT 'FRIENDS',
    status        VARCHAR(16) NOT NULL DEFAULT 'FRIENDS',
    friends_list  VARCHAR(16) NOT NULL DEFAULT 'ONLY_ME',
    following_list VARCHAR(16) NOT NULL DEFAULT 'ONLY_ME',
    followers_list VARCHAR(16) NOT NULL DEFAULT 'ONLY_ME'
);
