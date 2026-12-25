-- Server-side state for rotating refresh tokens.
-- NOTE: this table is not in CLAUDE.md's 14-table list; it exists because a
-- rotating refresh token cannot be enforced without storing something.
-- Only a SHA-256 hash of the token is stored, never the token itself.

CREATE TABLE refresh_tokens (
    id         uuid PRIMARY KEY,
    user_id    uuid        NOT NULL REFERENCES users (id),
    token_hash text        NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    created_at timestamptz NOT NULL
);
CREATE INDEX refresh_tokens_user_id_idx ON refresh_tokens (user_id);
