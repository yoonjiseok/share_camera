-- Wrong recovery passwords are also capped per 24 hours (CLAUDE.md "비밀번호로 되찾기").
-- The window starts at its first failure. Unlike pin_failed_count, a successful recovery
-- does not clear it; only a new or removed password does.
ALTER TABLE users
    ADD COLUMN pin_window_started_at   timestamptz,
    ADD COLUMN pin_window_failed_count integer NOT NULL DEFAULT 0;
