-- How many locked photos a payment opened. One that opened any counts as used and is not
-- refunded (CLAUDE.md "환불"). Rows from before this column keep 0.
ALTER TABLE payments
    ADD COLUMN unlocked_photo_count integer NOT NULL DEFAULT 0 CHECK (unlocked_photo_count >= 0);
