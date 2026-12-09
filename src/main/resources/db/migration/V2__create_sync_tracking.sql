CREATE TABLE sync_checkpoint (
    manga_id bigint NOT NULL REFERENCES manga (id),
    query_type text NOT NULL,
    confirmed_through timestamptz,
    window_start timestamptz,
    window_end timestamptz,
    next_offset integer NOT NULL DEFAULT 0 CHECK (next_offset >= 0),
    completed_at timestamptz,
    PRIMARY KEY (manga_id, query_type)
);

CREATE TABLE sync_run (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    manga_id bigint NOT NULL REFERENCES manga (id),
    trigger_type text NOT NULL,
    sync_type text NOT NULL,
    status text NOT NULL,
    requested_at timestamptz NOT NULL,
    started_at timestamptz,
    finished_at timestamptz,
    pages_processed integer NOT NULL DEFAULT 0 CHECK (pages_processed >= 0),
    publications_inserted integer NOT NULL DEFAULT 0 CHECK (publications_inserted >= 0),
    publications_updated integer NOT NULL DEFAULT 0 CHECK (publications_updated >= 0),
    result_code text,
    CHECK (finished_at IS NULL OR (started_at IS NOT NULL AND finished_at >= started_at))
);

CREATE INDEX sync_run_manga_started_idx ON sync_run (manga_id, started_at DESC, id DESC);

CREATE UNIQUE INDEX sync_run_one_open_per_manga_idx ON sync_run (manga_id)
    WHERE status IN ('PENDING', 'RUNNING');
