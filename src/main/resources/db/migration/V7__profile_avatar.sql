-- V7: серверный аватар профиля. Отдельная таблица, чтобы байты не читались
-- при каждом GET /profile. Версия (updated_at) позволяет клиентам кэшировать
-- картинку и подтягивать её на новом устройстве после входа в тот же аккаунт.

CREATE TABLE user_avatars (
    user_id    BIGINT       PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    data       BYTEA        NOT NULL,
    mime_type  VARCHAR(64)  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);
