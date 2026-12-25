-- Photos, hearts, file deletion queue, subscriptions, reports, blocks.
-- Common rules as in V1: server-generated uuid ids, timestamptz (UTC), text + CHECK,
-- soft delete timestamps, and no location data in any table.

CREATE TABLE photos (
    id              uuid PRIMARY KEY,
    gathering_id    uuid        NOT NULL REFERENCES gatherings (id),
    room_id         uuid        NOT NULL REFERENCES rooms (id),
    uploader_id     uuid        NOT NULL REFERENCES users (id),
    status          text        NOT NULL CHECK (status IN ('pending', 'ready', 'removed')),
    source          text        NOT NULL CHECK (source IN ('camera', 'import')),
    original_key    text        NOT NULL,
    thumb_key       text        NOT NULL,
    preview_key     text        NOT NULL,
    content_hash    text        NOT NULL,
    byte_size       bigint      NOT NULL CHECK (byte_size > 0),
    width           integer     NOT NULL CHECK (width > 0),
    height          integer     NOT NULL CHECK (height > 0),
    mime_type       text        NOT NULL,
    taken_at        timestamptz NOT NULL,
    created_at      timestamptz NOT NULL,
    uploaded_at     timestamptz,
    locked          boolean     NOT NULL DEFAULT false,
    lock_expires_at timestamptz,
    heart_count     integer     NOT NULL DEFAULT 0 CHECK (heart_count >= 0),
    removed_at      timestamptz,
    CHECK (status <> 'ready' OR uploaded_at IS NOT NULL),
    CHECK (status <> 'removed' OR removed_at IS NOT NULL),
    -- Only a ready photo can be locked, and a locked photo always has a removal date.
    CHECK (NOT locked OR (status = 'ready' AND lock_expires_at IS NOT NULL))
);
-- One live row per (gathering, uploader, hash). Removed rows are excluded so that a
-- photo that was taken out can be uploaded again.
CREATE UNIQUE INDEX photos_dedup_idx ON photos (gathering_id, uploader_id, content_hash)
    WHERE status <> 'removed';
CREATE INDEX photos_gathering_uploaded_idx ON photos (gathering_id, uploaded_at) WHERE status = 'ready';
CREATE INDEX photos_gathering_uploader_idx ON photos (gathering_id, uploader_id);
CREATE INDEX photos_gathering_hearts_idx ON photos (gathering_id, heart_count);
CREATE INDEX photos_lock_expires_idx ON photos (lock_expires_at) WHERE locked;
-- Withdrawal (all photos of one uploader) and the pending cleanup job.
CREATE INDEX photos_uploader_idx ON photos (uploader_id) WHERE status <> 'removed';
CREATE INDEX photos_pending_idx ON photos (created_at) WHERE status = 'pending';

CREATE TABLE hearts (
    photo_id   uuid        NOT NULL REFERENCES photos (id),
    user_id    uuid        NOT NULL REFERENCES users (id),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (photo_id, user_id)
);

-- Files are never deleted directly: their keys are queued here and a job deletes them.
CREATE TABLE storage_deletions (
    id         uuid PRIMARY KEY,
    object_key text        NOT NULL,
    reason     text        NOT NULL,
    due_at     timestamptz NOT NULL,
    done_at    timestamptz,
    created_at timestamptz NOT NULL
);
CREATE INDEX storage_deletions_due_idx ON storage_deletions (due_at) WHERE done_at IS NULL;

CREATE TABLE subscriptions (
    id                 uuid PRIMARY KEY,
    room_id            uuid        NOT NULL REFERENCES rooms (id),
    payer_id           uuid        NOT NULL REFERENCES users (id),
    store              text        NOT NULL CHECK (store IN ('app_store', 'play_store')),
    product_id         text        NOT NULL,
    -- The store's stable id of the subscription (original transaction id).
    store_ref          text        NOT NULL,
    status             text        NOT NULL CHECK (status IN ('active', 'grace', 'expired')),
    current_period_end timestamptz NOT NULL,
    grace_until        timestamptz,
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    UNIQUE (store, store_ref),
    CHECK (status <> 'grace' OR grace_until IS NOT NULL)
);
-- A room has at most one subscription whose benefits are in force (paid period or grace).
CREATE UNIQUE INDEX subscriptions_one_valid_per_room_idx ON subscriptions (room_id)
    WHERE status IN ('active', 'grace');
-- A person pays for at most one room at a time.
CREATE UNIQUE INDEX subscriptions_one_active_per_payer_idx ON subscriptions (payer_id)
    WHERE status = 'active';
CREATE INDEX subscriptions_room_idx ON subscriptions (room_id, updated_at DESC);

-- Raw payment notifications, stored before they are processed.
CREATE TABLE subscription_events (
    id                uuid PRIMARY KEY,
    provider_event_id text        NOT NULL UNIQUE,
    type              text        NOT NULL,
    payload           jsonb       NOT NULL,
    received_at       timestamptz NOT NULL,
    processed_at      timestamptz
);

CREATE TABLE reports (
    id             uuid PRIMARY KEY,
    reporter_id    uuid        NOT NULL REFERENCES users (id),
    photo_id       uuid        NOT NULL REFERENCES photos (id),
    target_user_id uuid        NOT NULL REFERENCES users (id),
    reason         text        NOT NULL,
    status         text        NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'resolved')),
    created_at     timestamptz NOT NULL
);
CREATE INDEX reports_open_idx ON reports (created_at) WHERE status = 'open';

CREATE TABLE blocks (
    blocker_id uuid        NOT NULL REFERENCES users (id),
    blocked_id uuid        NOT NULL REFERENCES users (id),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    CHECK (blocker_id <> blocked_id)
);
