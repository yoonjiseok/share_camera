-- "내 링크" is replaced by an optional 6-digit password (CLAUDE.md "비밀번호로 되찾기").
ALTER TABLE users
    DROP COLUMN recovery_token_hash,
    -- A salted PBKDF2 hash with its parameters; see PinHasher.
    ADD COLUMN pin_hash text,
    ADD COLUMN pin_failed_count integer NOT NULL DEFAULT 0,
    ADD COLUMN pin_locked_until timestamptz;

-- One session is one browser: rotating its refresh token keeps session_id, so that changing
-- the password can disconnect every browser but the calling one. Existing tokens: one each.
ALTER TABLE refresh_tokens ADD COLUMN session_id uuid;
UPDATE refresh_tokens SET session_id = id;
ALTER TABLE refresh_tokens ALTER COLUMN session_id SET NOT NULL;
