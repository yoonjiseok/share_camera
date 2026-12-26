-- Room-creator moderation (CLAUDE.md "방 관리").

-- Set while the creator keeps this participant out of the room. A kicked participant is
-- never a current member, so every check that asks for one refuses them.
ALTER TABLE room_members
    ADD COLUMN kicked_at timestamptz,
    ADD CONSTRAINT room_members_kicked_has_left_check CHECK (kicked_at IS NULL OR left_at IS NOT NULL);
CREATE INDEX room_members_kicked_idx ON room_members (room_id, kicked_at) WHERE kicked_at IS NOT NULL;
-- The paged member list.
CREATE INDEX room_members_listing_idx ON room_members (room_id, joined_at, user_id) WHERE left_at IS NULL;

-- Who took the photo out: the uploader or the room's creator. NULL for removals by the
-- server (retention, caps, merges) and for rows removed before this migration.
ALTER TABLE photos
    ADD COLUMN removed_by uuid REFERENCES users (id),
    ADD CONSTRAINT photos_removed_by_check CHECK (removed_by IS NULL OR status = 'removed');
