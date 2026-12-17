-- V6: серверный профиль, привязанный к учётной записи пользователя.
-- Дата рождения необязательна: день и месяц можно хранить без года
-- (тогда возраст не рассчитывается, а знак зодиака — рассчитывается).

ALTER TABLE users
    ADD COLUMN gender VARCHAR(16),
    ADD COLUMN birth_day SMALLINT,
    ADD COLUMN birth_month SMALLINT,
    ADD COLUMN birth_year SMALLINT,
    ADD COLUMN bio VARCHAR(300);

ALTER TABLE users
    ADD CONSTRAINT users_profile_gender_check
        CHECK (gender IS NULL OR gender IN ('MALE', 'FEMALE', 'OTHER')),
    ADD CONSTRAINT users_profile_birth_pair_check
        CHECK ((birth_day IS NULL) = (birth_month IS NULL)),
    ADD CONSTRAINT users_profile_birth_year_check
        CHECK (birth_year IS NULL OR birth_month IS NOT NULL),
    ADD CONSTRAINT users_profile_birth_month_check
        CHECK (birth_month IS NULL OR birth_month BETWEEN 1 AND 12),
    ADD CONSTRAINT users_profile_birth_day_check
        CHECK (birth_day IS NULL OR birth_day BETWEEN 1 AND 31),
    ADD CONSTRAINT users_profile_bio_length_check
        CHECK (bio IS NULL OR char_length(bio) <= 300);

CREATE TABLE user_interests (
    user_id  BIGINT      NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    interest VARCHAR(64) NOT NULL,
    PRIMARY KEY (user_id, interest)
);

CREATE INDEX idx_user_interests_user_id ON user_interests(user_id);
