-- V8: подтверждение текущей почты и смена почты по одноразовому коду.
-- В таблице только хеш кода (соль + SHA-256), срок и число попыток;
-- сам 6-значный код уходит письмом через SMTP и в БД не хранится.

CREATE TABLE email_verification_codes (
    id         BIGSERIAL    PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    purpose    VARCHAR(32)  NOT NULL CHECK (purpose IN ('VERIFY_CURRENT', 'CHANGE_EMAIL')),
    new_email  VARCHAR(255),
    code_hash  VARCHAR(255) NOT NULL,
    expires_at TIMESTAMPTZ  NOT NULL,
    attempts   INTEGER      NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    used_at    TIMESTAMPTZ,
    CHECK (purpose = 'VERIFY_CURRENT' OR new_email IS NOT NULL)
);

CREATE INDEX idx_email_verification_codes_user_purpose
    ON email_verification_codes (user_id, purpose, created_at DESC);
