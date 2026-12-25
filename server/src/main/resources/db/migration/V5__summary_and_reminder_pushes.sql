-- Two more notification kinds: the summary after a gathering ended (gathering_summary) and
-- the nudge when a room has not met for a while (gathering_reminder).
-- NOTE: neither kind nor these columns are in CLAUDE.md's "알림" row and table list yet.

-- Per-room switches, like the other kinds.
ALTER TABLE room_members
    ADD COLUMN notify_summary  boolean NOT NULL DEFAULT true,
    ADD COLUMN notify_reminder boolean NOT NULL DEFAULT true;

-- When the gathering's summary was handled: sent, or decided that there is nothing to send
-- (no photo, or the gathering ended too long ago). NULL = still to do. This is what makes
-- the summary go out once, also when it waits for the end of the quiet hours or the server
-- restarts in between.
ALTER TABLE gatherings
    ADD COLUMN summary_sent_at timestamptz,
    ADD CHECK (summary_sent_at IS NULL OR status = 'closed');
-- Gatherings that ended before this feature existed get no summary.
UPDATE gatherings SET summary_sent_at = ended_at WHERE status = 'closed';
CREATE INDEX gatherings_summary_pending_idx ON gatherings (ended_at)
    WHERE status = 'closed' AND summary_sent_at IS NULL;

-- When the room was last nudged to meet again. A room is nudged once per gap: again only
-- after a gathering ended later than this.
ALTER TABLE rooms
    ADD COLUMN reminder_sent_at timestamptz;
-- Rooms that were already quiet before this feature existed are not nudged for that gap.
UPDATE rooms r SET reminder_sent_at = now()
 WHERE EXISTS (SELECT 1 FROM gatherings g WHERE g.room_id = r.id AND g.status = 'closed');
