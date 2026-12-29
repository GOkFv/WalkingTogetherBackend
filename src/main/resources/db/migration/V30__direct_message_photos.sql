-- V30: фото в личных сообщениях (переиспользуем хранилище user_media).
-- image_url хранит локальный путь вида /api/v1/media/{id}/content.
ALTER TABLE direct_messages
    ADD COLUMN image_url VARCHAR(500);

-- Медиа личного чата помечается получателем (собеседником): владелец строки —
-- отправитель, доступ к content получает владелец ИЛИ direct_peer_id.
ALTER TABLE user_media
    ADD COLUMN direct_peer_id BIGINT REFERENCES users (id) ON DELETE SET NULL;

CREATE INDEX idx_user_media_direct_peer ON user_media (direct_peer_id)
    WHERE direct_peer_id IS NOT NULL;
