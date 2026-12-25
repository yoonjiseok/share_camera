-- Per-kind notification switches, provider unlink on withdrawal, and subscriptions per
-- person instead of per room.

-- CLAUDE.md "알림": every kind can be switched off. notify_limit is the "limit approaching"
-- kind; notify_locked_expiring is the "삭제 예정" kind (locked photos about to be deleted,
-- and the notice before a room that is no longer subscribed loses its old photos).
ALTER TABLE room_members
    ADD COLUMN notify_limit           boolean NOT NULL DEFAULT true,
    ADD COLUMN notify_locked_expiring boolean NOT NULL DEFAULT true;

-- Apple requires the app's tokens to be revoked when an account is deleted. The refresh
-- token obtained at login is kept only for that, encrypted (AES-256-GCM, key from the
-- environment). NULL for Kakao identities and when Apple revocation is not configured.
ALTER TABLE auth_identities
    ADD COLUMN apple_refresh_token_enc text;

-- Unlink requests to the login provider that withdrawal could not finish yet.
-- NOTE: not in CLAUDE.md's 14-table list. Withdrawal deletes auth_identities at once, so
-- what the provider call needs is parked here until the call succeeded or was given up:
-- payload is the Kakao user id (kakao) or the encrypted Apple refresh token (apple), and it
-- is erased (NULL) as soon as the row is done or given up.
CREATE TABLE provider_unlinks (
    id              uuid PRIMARY KEY,
    user_id         uuid        NOT NULL REFERENCES users (id),
    provider        text        NOT NULL CHECK (provider IN ('kakao', 'apple')),
    payload         text,
    attempts        integer     NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamptz NOT NULL,
    created_at      timestamptz NOT NULL,
    done_at         timestamptz,
    gave_up_at      timestamptz,
    -- The identifier is kept exactly as long as the request is still open.
    CHECK ((payload IS NOT NULL) = (done_at IS NULL AND gave_up_at IS NULL))
);
CREATE INDEX provider_unlinks_open_idx ON provider_unlinks (next_attempt_at)
    WHERE done_at IS NULL AND gave_up_at IS NULL;

-- Subscriptions now belong to a person, not to a room (CLAUDE.md "요금제 규칙"): a room is a
-- subscribed room while one of its current members has an active subscription. The table is
-- rebuilt; rows of the per-room model are not carried over (no production data exists yet).
DROP TABLE subscriptions;

CREATE TABLE subscriptions (
    id                 uuid PRIMARY KEY,
    user_id            uuid        NOT NULL REFERENCES users (id),
    store              text        NOT NULL CHECK (store IN ('app_store', 'play_store')),
    product_id         text        NOT NULL,
    -- The store's stable id of the subscription (original transaction id).
    store_ref          text        NOT NULL,
    status             text        NOT NULL CHECK (status IN ('active', 'expired')),
    current_period_end timestamptz NOT NULL,
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    UNIQUE (store, store_ref)
);
-- A person has at most one subscription in force.
CREATE UNIQUE INDEX subscriptions_one_active_per_user_idx ON subscriptions (user_id)
    WHERE status = 'active';
CREATE INDEX subscriptions_user_idx ON subscriptions (user_id, updated_at DESC);
-- The hourly expiry job.
CREATE INDEX subscriptions_period_end_idx ON subscriptions (current_period_end) WHERE status = 'active';

-- When the room stopped being a subscribed room (its last subscriber's period ended, or the
-- subscriber left or withdrew); NULL while it is subscribed and for rooms that never were.
-- For the grace period after it, the room's photos are exempt from the free retention.
-- coverage_notice_sent_at makes the "photos will be deleted" notice go out once per
-- coverage end (not in CLAUDE.md's column list; it is only this marker).
ALTER TABLE rooms
    ADD COLUMN coverage_ended_at       timestamptz,
    ADD COLUMN coverage_notice_sent_at timestamptz,
    ADD CHECK (coverage_notice_sent_at IS NULL OR coverage_ended_at IS NOT NULL);
