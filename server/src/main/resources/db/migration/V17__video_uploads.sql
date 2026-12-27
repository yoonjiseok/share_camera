-- Video in prepaid rooms. A video is a row of photos like any other; its original is uploaded
-- in parts (S3 multipart), the two posters like a photo's reduced copies.
ALTER TABLE photos
    ADD COLUMN media_type       text NOT NULL DEFAULT 'photo' CHECK (media_type IN ('photo', 'video')),
    -- As the browser declared it; the server cannot check it.
    ADD COLUMN duration_ms      integer CHECK (duration_ms > 0),
    -- The multipart upload of a pending video, and the part size it was planned with.
    ADD COLUMN upload_id        text,
    ADD COLUMN upload_part_size integer CHECK (upload_part_size > 0);

-- The video caps count the videos of one room.
CREATE INDEX photos_room_video_idx ON photos (room_id) WHERE media_type = 'video' AND status <> 'removed';

-- A queued row with an upload_id first aborts that multipart upload of object_key, then deletes
-- the object. Queued rows are retried until both succeed.
ALTER TABLE storage_deletions ADD COLUMN upload_id text;
