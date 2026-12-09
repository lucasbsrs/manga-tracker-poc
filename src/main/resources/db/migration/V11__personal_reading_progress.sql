CREATE TABLE user_chapter_read (
    user_id bigint NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    chapter_id bigint NOT NULL REFERENCES chapter(id),
    read_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, chapter_id)
);
CREATE INDEX user_chapter_read_chapter_idx ON user_chapter_read(chapter_id);
