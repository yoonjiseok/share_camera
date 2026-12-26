-- A room's first refund holds the free retention back until this time. Set once and never
-- cleared: a value, however old, means the room has had its one grace. Kept apart from
-- coverage_ended_at, which the screen reads as the time a subscription ended.
ALTER TABLE rooms ADD COLUMN refund_grace_until timestamptz;
