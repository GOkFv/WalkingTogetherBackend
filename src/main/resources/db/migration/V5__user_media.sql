-- V5: медиа пользователя (фото/видео моменты, привязанные к маршруту и/или прогулке).
-- Бинарное содержимое в БД не хранится: только относительный путь в MEDIA_ROOT
-- (storage_path = "{userId}/{uuid}.{ext}"), метаданные и владелец.
--
-- route_id/walk_id обнуляются при удалении маршрута/прогулки (ON DELETE SET NULL),
-- чтобы медиа не исчезало вместе с ними; удаление пользователя каскадно удаляет
-- его медиа-записи. Удаление самой записи — soft delete (deleted_at).

CREATE TABLE IF NOT EXISTS user_media (
    id           BIGSERIAL PRIMARY KEY,
    user_id      BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    route_id     BIGINT      REFERENCES routes (id) ON DELETE SET NULL,
    walk_id      BIGINT      REFERENCES walks (id) ON DELETE SET NULL,
    kind         VARCHAR(16) NOT NULL,
    storage_path TEXT        NOT NULL,
    mime_type    VARCHAR(100),
    size_bytes   BIGINT,
    latitude     DOUBLE PRECISION,
    longitude    DOUBLE PRECISION,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at   TIMESTAMPTZ,
    CONSTRAINT user_media_kind_chk CHECK (kind IN ('PHOTO', 'VIDEO'))
);

CREATE INDEX IF NOT EXISTS user_media_user_idx ON user_media (user_id);
CREATE INDEX IF NOT EXISTS user_media_route_idx ON user_media (route_id);
CREATE INDEX IF NOT EXISTS user_media_walk_idx ON user_media (walk_id);
