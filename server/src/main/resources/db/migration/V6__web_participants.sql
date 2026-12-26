-- The move from a native app to a website (CLAUDE.md, 2026-12-26): participants without login
-- and their "내 링크", no Apple login, no notifications, photos picked instead of imported.

-- "내 링크": only the SHA-256 hash of the secret is stored.
ALTER TABLE users ADD COLUMN recovery_token_hash text;
CREATE UNIQUE INDEX users_recovery_token_hash_idx ON users (recovery_token_hash)
    WHERE recovery_token_hash IS NOT NULL;

-- Apple login is gone. Open Apple revocations cannot be made any more and go with it.
DELETE FROM auth_identities WHERE provider = 'apple';
ALTER TABLE auth_identities
    DROP COLUMN apple_refresh_token_enc,
    DROP CONSTRAINT auth_identities_provider_check,
    ADD CONSTRAINT auth_identities_provider_check CHECK (provider IN ('kakao'));

DELETE FROM provider_unlinks WHERE provider = 'apple';
ALTER TABLE provider_unlinks
    DROP CONSTRAINT provider_unlinks_provider_check,
    ADD CONSTRAINT provider_unlinks_provider_check CHECK (provider IN ('kakao'));

-- No push notifications: no devices, no per-room switches, no "already sent" markers.
DROP TABLE devices;

ALTER TABLE room_members
    DROP COLUMN notify_gathering,
    DROP COLUMN notify_new_photo,
    DROP COLUMN notify_limit,
    DROP COLUMN notify_locked_expiring,
    DROP COLUMN notify_summary,
    DROP COLUMN notify_reminder;

-- CASCADE takes the CHECK constraints and the index that name these columns.
ALTER TABLE gatherings DROP COLUMN summary_sent_at CASCADE;

ALTER TABLE rooms
    DROP COLUMN reminder_sent_at,
    DROP COLUMN coverage_notice_sent_at CASCADE;

-- "모임 사진 가져오기" became "사진 고르기".
ALTER TABLE photos DROP CONSTRAINT photos_source_check;
UPDATE photos SET source = 'picker' WHERE source = 'import';
ALTER TABLE photos ADD CONSTRAINT photos_source_check CHECK (source IN ('camera', 'picker'));
