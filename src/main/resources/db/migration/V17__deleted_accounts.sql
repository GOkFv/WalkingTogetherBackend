-- V17: tombstone deleted user ids so already-issued JWTs stop validating immediately.
CREATE TABLE deleted_accounts (
    user_id BIGINT PRIMARY KEY,
    deleted_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
