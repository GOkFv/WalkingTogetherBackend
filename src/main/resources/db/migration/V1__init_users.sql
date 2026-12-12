-- V1: базовые пользователи.
-- На существующей базе, где таблица users уже создана старым SchemaUtils.create,
-- Flyway сделает baseline(1) и пропустит этот скрипт; недостающие колонки добавит V2.

CREATE TABLE IF NOT EXISTS users (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(255) NOT NULL UNIQUE,
    password_hash  VARCHAR(255) NOT NULL,
    username       VARCHAR(50)  NOT NULL,
    email_verified BOOLEAN      NOT NULL DEFAULT false,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
