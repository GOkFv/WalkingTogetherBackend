-- V15: ответы на сообщения в чате. Храним снимок автора/текста, чтобы превью
-- оставалось понятным даже после мягкого удаления исходного сообщения.
ALTER TABLE chat_messages
    ADD COLUMN reply_to_id BIGINT,
    ADD COLUMN reply_to_sender VARCHAR(100),
    ADD COLUMN reply_to_text VARCHAR(500);
