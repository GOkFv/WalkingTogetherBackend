-- V26: приватная зона дома владельца.
ALTER TABLE user_privacy_settings ADD COLUMN home_latitude DOUBLE PRECISION;
ALTER TABLE user_privacy_settings ADD COLUMN home_longitude DOUBLE PRECISION;
ALTER TABLE user_privacy_settings ADD COLUMN home_radius_meters DOUBLE PRECISION NOT NULL DEFAULT 200;
