CREATE TABLE manga (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    provider text NOT NULL,
    external_id text NOT NULL,
    titles jsonb NOT NULL,
    original_language text,
    status text,
    tracking_started_at timestamptz NOT NULL,
    UNIQUE (provider, external_id)
);

CREATE TABLE chapter (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    manga_id bigint NOT NULL REFERENCES manga (id),
    volume text,
    chapter_number text,
    unnumbered_publication_external_id text,
    CHECK ((chapter_number IS NULL) = (unnumbered_publication_external_id IS NOT NULL)),
    UNIQUE (manga_id, unnumbered_publication_external_id)
);

CREATE UNIQUE INDEX chapter_numbered_identity_idx
    ON chapter (manga_id, volume, chapter_number) NULLS NOT DISTINCT
    WHERE chapter_number IS NOT NULL;

CREATE TABLE chapter_publication (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    provider text NOT NULL,
    external_id text NOT NULL,
    chapter_id bigint NOT NULL REFERENCES chapter (id),
    title text,
    translated_language text NOT NULL,
    publish_at timestamptz,
    updated_at timestamptz,
    first_seen_at timestamptz NOT NULL,
    detection_delay_seconds numeric CHECK (detection_delay_seconds >= 0),
    UNIQUE (provider, external_id)
);

CREATE INDEX chapter_publication_chapter_language_idx
    ON chapter_publication (chapter_id, translated_language);
