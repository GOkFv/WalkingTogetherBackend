-- V9: остатки локального состояния переезжают в аккаунт +
-- код восстановления пароля использует ту же таблицу одноразовых кодов.

ALTER TABLE users
    ADD COLUMN availability_status VARCHAR(16) NOT NULL DEFAULT 'HIDDEN';

ALTER TABLE users
    ADD CONSTRAINT users_availability_status_check
        CHECK (availability_status IN ('HIDDEN', 'READY', 'WALKING'));

CREATE TABLE user_saved_places (
    user_id   BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    place_id  VARCHAR(64) NOT NULL,
    saved_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, place_id)
);

CREATE INDEX idx_user_saved_places_user_saved_at
    ON user_saved_places (user_id, saved_at DESC);

ALTER TABLE email_verification_codes
    DROP CONSTRAINT email_verification_codes_purpose_check;

ALTER TABLE email_verification_codes
    ADD CONSTRAINT email_verification_codes_purpose_check
        CHECK (purpose IN ('VERIFY_CURRENT', 'CHANGE_EMAIL', 'RESET_PASSWORD'));
