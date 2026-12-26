-- Payment moves from the person to the room (CLAUDE.md "요금제 규칙", 2026-12-26).

-- A room is free, prepaid (one event) or subscribed. The prepaid columns are set exactly
-- while the room is prepaid; a coverage end is only kept by a room that went back to free.
ALTER TABLE rooms
    ADD COLUMN plan         text NOT NULL DEFAULT 'free' CHECK (plan IN ('free', 'prepaid', 'subscription')),
    ADD COLUMN prepaid_tier text CHECK (prepaid_tier IN ('small', 'medium', 'large')),
    -- The event's Korean calendar date.
    ADD COLUMN event_date   date,
    -- Uploads are accepted from upload_from (inclusive) until upload_until (exclusive).
    ADD COLUMN upload_from  timestamptz,
    ADD COLUMN upload_until timestamptz,
    ADD COLUMN keep_until   timestamptz,
    ADD CONSTRAINT rooms_prepaid_fields_check CHECK (
        num_nonnulls(prepaid_tier, event_date, upload_from, upload_until, keep_until)
            = CASE WHEN plan = 'prepaid' THEN 5 ELSE 0 END),
    ADD CONSTRAINT rooms_coverage_end_check CHECK (coverage_ended_at IS NULL OR plan = 'free'),
    -- The member cap now follows from plan and tier.
    DROP COLUMN max_members;
CREATE INDEX rooms_keep_until_idx ON rooms (keep_until) WHERE plan = 'prepaid';

-- The one gathering of a prepaid room.
ALTER TABLE gatherings ADD COLUMN is_event boolean NOT NULL DEFAULT false;
CREATE UNIQUE INDEX gatherings_one_event_per_room_idx ON gatherings (room_id) WHERE is_event;

-- Rooms that a per-person subscription covers until now become free rooms. They get the
-- same grace as a room whose subscription ended, so their old photos are not deleted by
-- the next nightly job.
UPDATE rooms r SET coverage_ended_at = now()
 WHERE EXISTS (SELECT 1 FROM room_members m
                 JOIN users u ON u.id = m.user_id AND u.status = 'active'
                 JOIN subscriptions s ON s.user_id = m.user_id AND s.status = 'active'
                WHERE m.room_id = r.id AND m.left_at IS NULL);

-- Per-person subscriptions and their store notifications are dropped, rows included: there
-- is no production data.
DROP TABLE subscription_events;
DROP TABLE subscriptions;

-- A room's subscription. No billing key column yet: the payment provider is not chosen.
CREATE TABLE subscriptions (
    id                  uuid PRIMARY KEY,
    room_id             uuid        NOT NULL REFERENCES rooms (id),
    payer_id            uuid        NOT NULL REFERENCES users (id),
    status              text        NOT NULL CHECK (status IN ('active', 'expired')),
    current_period_end  timestamptz NOT NULL,
    cancel_requested_at timestamptz,
    created_at          timestamptz NOT NULL,
    updated_at          timestamptz NOT NULL
);
-- A room has at most one subscription in force.
CREATE UNIQUE INDEX subscriptions_one_active_per_room_idx ON subscriptions (room_id) WHERE status = 'active';
CREATE INDEX subscriptions_payer_idx ON subscriptions (payer_id) WHERE status = 'active';
-- The hourly expiry job.
CREATE INDEX subscriptions_period_end_idx ON subscriptions (current_period_end) WHERE status = 'active';

-- A prepaid room's caps are counted per room and per uploader at every upload, and a room's
-- page counts them too.
CREATE INDEX photos_room_idx ON photos (room_id, status, uploader_id);
