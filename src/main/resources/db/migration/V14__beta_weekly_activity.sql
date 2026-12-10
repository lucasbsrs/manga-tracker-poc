CREATE TABLE beta_weekly_activity (
    user_id bigint NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    week_start date NOT NULL CHECK (EXTRACT(ISODOW FROM week_start) = 1),
    PRIMARY KEY (user_id, week_start)
);

CREATE INDEX beta_weekly_activity_week_idx ON beta_weekly_activity (week_start);
