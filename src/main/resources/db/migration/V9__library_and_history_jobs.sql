CREATE TABLE user_library (
    user_id bigint NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    manga_id bigint NOT NULL REFERENCES manga(id),
    status text NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('READING', 'PLANNED', 'COMPLETED', 'PAUSED', 'DROPPED')),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, manga_id)
);
CREATE INDEX user_library_manga_idx ON user_library(manga_id);

CREATE TABLE tracking_job (
    manga_id bigint PRIMARY KEY REFERENCES manga(id),
    state text NOT NULL CHECK (state IN ('PENDING', 'RUNNING', 'COMPLETED', 'PARTIAL', 'FAILED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    result_code text
);
CREATE INDEX tracking_job_due_idx ON tracking_job(next_attempt_at, manga_id)
    WHERE state IN ('PENDING', 'RUNNING');
