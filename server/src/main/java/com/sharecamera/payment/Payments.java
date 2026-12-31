package com.sharecamera.payment;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reading payments, each with its refund decision. Changes are in {@link PaymentService}. */
@Component
public class Payments {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    /** A payment with the id of who made it. */
    public record Owned(UUID payerId, Payment payment) {}

    public record Page(List<Payment> payments, String nextCursor) {}

    /** A payment as the operator sees it: the payer's view plus who paid. */
    public record Listed(UUID payerId, @JsonUnwrapped Payment payment) {}

    private static final String LATEST = " ORDER BY l.paid_at DESC, l.id DESC LIMIT 1)";

    // "inForce", "used", "gathering_started" and "member_joined" are the facts of RefundPolicy.
    private static final String SELECT = """
            SELECT p.id, p.room_id, p.payer_id, r.name, r.deleted_at IS NOT NULL AS room_deleted, p.kind, p.prepaid_tier, p.amount, p.paid_at,
                   p.status, p.refunded_at, p.unlocked_photo_count,
                   CASE p.kind
                       WHEN 'prepaid' THEN r.plan = 'prepaid' AND p.id = (
                           SELECT l.id FROM payments l
                            WHERE l.room_id = p.room_id AND l.kind = 'prepaid' AND l.status = 'paid'
                           """ + LATEST + """

                       ELSE EXISTS (SELECT 1 FROM subscriptions s
                                     WHERE s.id = p.subscription_id AND s.status = 'active')
                            AND p.id = (
                           SELECT l.id FROM payments l
                            WHERE l.subscription_id = p.subscription_id AND l.status = 'paid'
                           """ + LATEST + """

                   END AS in_force,
                   CASE p.kind
                       WHEN 'prepaid' THEN EXISTS (
                           SELECT 1 FROM photos ph JOIN gatherings g ON g.id = ph.gathering_id
                            WHERE ph.room_id = p.room_id
                              AND ((g.is_event AND ph.uploaded_at IS NOT NULL)
                                   -- An earlier gathering takes photos for a day after the
                                   -- purchase closed it, without the free limit.
                                   OR ph.uploaded_at >= p.paid_at))
                       ELSE EXISTS (
                           SELECT 1 FROM photos ph
                            WHERE ph.room_id = p.room_id AND ph.uploaded_at >= p.paid_at)
                   END AS used,
                   p.kind = 'subscription' AND EXISTS (
                       SELECT 1 FROM gatherings g
                        WHERE g.room_id = p.room_id AND g.started_at >= p.paid_at) AS gathering_started,
                   EXISTS (
                       SELECT 1 FROM room_members m
                        WHERE m.room_id = p.room_id AND m.user_id <> p.payer_id
                          AND (m.joined_at >= p.paid_at OR m.rejoined_at >= p.paid_at)) AS member_joined
              FROM payments p
              JOIN rooms r ON r.id = p.room_id
            """;

    private final JdbcClient jdbc;
    private final Duration subscriptionWindow;

    public Payments(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.subscriptionWindow = properties.refund().subscriptionWindow();
    }

    public Optional<Owned> find(UUID paymentId, Instant now) {
        return jdbc.sql(SELECT + " WHERE p.id = :id")
                .param("id", paymentId)
                .query((rs, n) -> map(rs, now))
                .optional();
    }

    /** The payment the room's plan rests on now, if it was paid for. */
    public Optional<Owned> inForce(UUID roomId, Instant now) {
        // In force is at most one per room: a room is on one plan at a time.
        return jdbc.sql("SELECT * FROM (" + SELECT + " WHERE p.room_id = :roomId) x WHERE in_force")
                .param("roomId", roomId)
                .query((rs, n) -> map(rs, now))
                .optional();
    }

    /** The person's own payments, newest first. */
    public Page paidBy(UUID payerId, String cursor, Integer limit, Instant now) {
        int pageSize = limit == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(limit, MAX_PAGE_SIZE));
        StringBuilder sql = new StringBuilder(SELECT).append(" WHERE p.payer_id = :payerId");
        Map<String, Object> params = new HashMap<>();
        params.put("payerId", payerId);
        params.put("limit", pageSize + 1);
        if (cursor != null && !cursor.isBlank()) {
            Cursor after = Cursor.decode(cursor);
            sql.append(" AND (p.paid_at, p.id) < (CAST(:cursorAt AS timestamptz), CAST(:cursorId AS uuid))");
            params.put("cursorAt", Db.ts(after.paidAt()));
            params.put("cursorId", after.id());
        }
        sql.append(" ORDER BY p.paid_at DESC, p.id DESC LIMIT :limit");
        List<Payment> payments = new ArrayList<>(jdbc.sql(sql.toString())
                .params(params)
                .query((rs, n) -> map(rs, now).payment())
                .list());
        String nextCursor = null;
        if (payments.size() > pageSize) {
            payments = payments.subList(0, pageSize);
            Payment last = payments.get(pageSize - 1);
            nextCursor = new Cursor(last.paidAt(), last.paymentId()).encode();
        }
        return new Page(payments, nextCursor);
    }

    /** For the operator: the newest payments of a room, of a payer, or of both together. */
    public List<Listed> list(UUID roomId, UUID payerId, Instant now) {
        return jdbc.sql(SELECT + """
                         WHERE (CAST(:roomId AS uuid) IS NULL OR p.room_id = :roomId)
                           AND (CAST(:payerId AS uuid) IS NULL OR p.payer_id = :payerId)
                         ORDER BY p.paid_at DESC, p.id DESC LIMIT :limit
                        """)
                .param("roomId", roomId, java.sql.Types.OTHER)
                .param("payerId", payerId, java.sql.Types.OTHER)
                .param("limit", MAX_PAGE_SIZE)
                .query((rs, n) -> {
                    Owned owned = map(rs, now);
                    return new Listed(owned.payerId(), owned.payment());
                })
                .list();
    }

    private Owned map(ResultSet rs, Instant now) throws SQLException {
        String kind = rs.getString("kind");
        String status = rs.getString("status");
        Instant paidAt = Db.instant(rs, "paid_at");
        RefundPolicy.Decision decision = RefundPolicy.decide(
                new RefundPolicy.Facts(kind, status, paidAt, rs.getBoolean("in_force"),
                        rs.getInt("unlocked_photo_count") > 0,
                        rs.getBoolean("used"),
                        rs.getBoolean("gathering_started"),
                        rs.getBoolean("member_joined")),
                subscriptionWindow,
                now);
        return new Owned(
                Db.uuid(rs, "payer_id"),
                new Payment(
                        Db.uuid(rs, "id"),
                        Db.uuid(rs, "room_id"),
                        rs.getString("name"),
                        rs.getBoolean("room_deleted"),
                        kind,
                        rs.getString("prepaid_tier"),
                        rs.getInt("amount"),
                        paidAt,
                        status,
                        Db.instant(rs, "refunded_at"),
                        decision.refundable(),
                        decision.reason(),
                        decision.deadline()));
    }

    /** Position in the list: the sort keys of the last payment of the previous page. */
    private record Cursor(Instant paidAt, UUID id) {

        String encode() {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString((paidAt + "|" + id).getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String cursor) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
                if (parts.length != 2) {
                    throw new IllegalArgumentException("unexpected cursor shape");
                }
                return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
            } catch (RuntimeException e) {
                throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
            }
        }
    }
}
