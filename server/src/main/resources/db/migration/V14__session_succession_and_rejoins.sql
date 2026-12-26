-- Which token a rotation issued in this one's place, so that a rotation whose answer never
-- reached the browser can be done again. NULL in rows rotated before this migration, which
-- therefore still end their session when presented again. No foreign key: the daily purge
-- removes old rows one at a time of its own choosing.
ALTER TABLE refresh_tokens ADD COLUMN replaced_by uuid;
-- True when the token was taken back unused because the one before it was presented again.
-- Presenting it later ends the session.
ALTER TABLE refresh_tokens ADD COLUMN superseded boolean NOT NULL DEFAULT false;

-- When a participant who had left last came back. joined_at keeps the first time.
ALTER TABLE room_members ADD COLUMN rejoined_at timestamptz;
