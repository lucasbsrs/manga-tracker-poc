ALTER TABLE app_user ADD COLUMN display_name varchar(80),
    ADD COLUMN credential_version integer NOT NULL DEFAULT 0;

ALTER TABLE invitation ADD COLUMN recovery_user_id bigint REFERENCES app_user(id) ON DELETE CASCADE;
CREATE INDEX invitation_recovery_user_idx ON invitation (recovery_user_id);
CREATE INDEX invitation_expires_idx ON invitation (expires_at);

CREATE TABLE user_preferences (
    user_id bigint NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    language varchar(12) NOT NULL,
    position integer NOT NULL CHECK (position BETWEEN 0 AND 4),
    PRIMARY KEY (user_id, language),
    UNIQUE (user_id, position)
);
