-- V3: push-токены устройств (RuStore Push). Один токен принадлежит ровно одному
-- пользователю: при входе другого аккаунта на том же устройстве строка
-- переназначается (repository.upsertToken), поэтому token UNIQUE.

CREATE TABLE IF NOT EXISTS push_tokens (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token      TEXT        NOT NULL UNIQUE,
    platform   VARCHAR(32) NOT NULL DEFAULT 'RUSTORE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Аудитория чата читает токены сразу по нескольким user_id.
CREATE INDEX IF NOT EXISTS push_tokens_user_idx ON push_tokens (user_id);
