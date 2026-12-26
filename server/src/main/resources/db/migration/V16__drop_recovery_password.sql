-- The recovery password is gone (owner's decision): a participant comes back with Kakao, and a
-- guest who loses the browser data cannot be recovered.
ALTER TABLE users
    DROP COLUMN pin_hash,
    DROP COLUMN pin_failed_count,
    DROP COLUMN pin_locked_until,
    DROP COLUMN pin_window_started_at,
    DROP COLUMN pin_window_failed_count;
