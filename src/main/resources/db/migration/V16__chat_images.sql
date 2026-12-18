-- V16: изображения в сообщениях чата (URL медиа, загруженного участником маршрута).
ALTER TABLE chat_messages
    ADD COLUMN image_url VARCHAR(500);
