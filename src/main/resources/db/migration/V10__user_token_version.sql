-- V10: old JWT access tokens are rejected after a password reset.
ALTER TABLE users
    ADD COLUMN token_version INTEGER NOT NULL DEFAULT 0;
