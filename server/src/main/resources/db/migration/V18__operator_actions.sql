-- Operator tooling: what the operator did, and how a report was closed.

-- One row per mutating admin call. detail holds ids, counts, flags and the operator's own
-- short reason; never nicknames, login identifiers or other personal data. No foreign keys:
-- the trail stays whatever happens to its target.
CREATE TABLE operator_actions (
    id          uuid PRIMARY KEY,
    action      text        NOT NULL,
    target_type text        NOT NULL CHECK (target_type IN ('photo', 'room', 'user', 'payment', 'report')),
    target_id   uuid,
    detail      jsonb       NOT NULL,
    created_at  timestamptz NOT NULL
);
CREATE INDEX operator_actions_target_idx ON operator_actions (target_id, created_at);

-- Both NULL for open reports, and for reports resolved by hand before this migration.
ALTER TABLE reports
    ADD COLUMN resolved_at     timestamptz,
    ADD COLUMN resolution_note text,
    ADD CONSTRAINT reports_resolution_check
        CHECK (status = 'resolved' OR (resolved_at IS NULL AND resolution_note IS NULL));
