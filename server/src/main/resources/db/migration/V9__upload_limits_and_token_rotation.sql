-- What the browser declared for the two reduced copies (the original's size and type are
-- byte_size and mime_type). Each upload address only takes exactly this, and completion checks
-- it again. NULL only in rows made before this migration.
ALTER TABLE photos
    ADD COLUMN thumb_byte_size   bigint CHECK (thumb_byte_size > 0),
    ADD COLUMN thumb_mime_type   text,
    ADD COLUMN preview_byte_size bigint CHECK (preview_byte_size > 0),
    ADD COLUMN preview_mime_type text;

-- True when the token was revoked because it was exchanged for a new one (revoked_at is then
-- the time of the exchange). Presenting such a token again later ends its session.
ALTER TABLE refresh_tokens ADD COLUMN rotated boolean NOT NULL DEFAULT false;
CREATE INDEX refresh_tokens_session_id_idx ON refresh_tokens (session_id);

-- Upload completion removes queued rows by key, and the daily purge finds old finished ones.
CREATE INDEX storage_deletions_open_key_idx ON storage_deletions (object_key) WHERE done_at IS NULL;
CREATE INDEX storage_deletions_done_idx ON storage_deletions (done_at) WHERE done_at IS NOT NULL;
