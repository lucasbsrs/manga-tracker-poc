ALTER TABLE manga ADD COLUMN alternate_titles jsonb NOT NULL DEFAULT '[]'::jsonb
    CHECK (jsonb_typeof(alternate_titles) = 'array');
