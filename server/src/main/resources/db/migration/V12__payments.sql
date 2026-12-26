-- One payment (CLAUDE.md "결제"): a prepaid purchase, or one period of a room's subscription.
-- No payment events, billing key or webhook data yet: the payment provider is not chosen.
CREATE TABLE payments (
    id                  uuid PRIMARY KEY,
    room_id             uuid        NOT NULL REFERENCES rooms (id),
    payer_id            uuid        NOT NULL REFERENCES users (id),
    kind                text        NOT NULL CHECK (kind IN ('prepaid', 'subscription')),
    -- The tier bought; the room forgets it when the payment is refunded.
    prepaid_tier        text        CHECK (prepaid_tier IN ('small', 'medium', 'large')),
    -- The subscription a period belongs to, so that a refund only ever ends that one.
    subscription_id     uuid        REFERENCES subscriptions (id),
    -- The end of the period this payment covers.
    period_end          timestamptz,
    -- KRW, VAT included.
    amount              integer     NOT NULL CHECK (amount > 0),
    provider_payment_id text        NOT NULL UNIQUE,
    status              text        NOT NULL CHECK (status IN ('paid', 'cancelled', 'refunded')),
    paid_at             timestamptz NOT NULL,
    refunded_at         timestamptz,
    CHECK ((kind = 'prepaid') = (prepaid_tier IS NOT NULL)),
    CHECK ((kind = 'subscription') = (subscription_id IS NOT NULL)),
    CHECK ((kind = 'subscription') = (period_end IS NOT NULL)),
    CHECK ((status = 'refunded') = (refunded_at IS NOT NULL))
);
-- "결제 내역", newest first.
CREATE INDEX payments_payer_idx ON payments (payer_id, paid_at DESC, id DESC);
CREATE INDEX payments_room_idx ON payments (room_id, paid_at DESC);
CREATE INDEX payments_subscription_idx ON payments (subscription_id, paid_at DESC)
    WHERE subscription_id IS NOT NULL;
