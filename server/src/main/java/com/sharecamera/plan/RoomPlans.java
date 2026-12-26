package com.sharecamera.plan;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What a room's plan allows (CLAUDE.md "요금제 규칙"). Reading and rules only; every change of
 * a plan is in {@link RoomPlanService}.
 */
@Component
public class RoomPlans {

    public static final String FREE = "free";
    public static final String PREPAID = "prepaid";
    public static final String SUBSCRIPTION = "subscription";

    public static final String TIER_SMALL = "small";
    public static final String TIER_MEDIUM = "medium";
    public static final String TIER_LARGE = "large";

    /** Event dates are Korean calendar dates. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("M월 d일");

    /** The prepaid fields are null unless the plan is prepaid. */
    public record Terms(
            String plan,
            String prepaidTier,
            LocalDate eventDate,
            Instant uploadFrom,
            Instant uploadUntil,
            Instant keepUntil,
            Instant coverageEndedAt,
            Instant refundGraceUntil) {

        public boolean free() {
            return plan.equals(FREE);
        }

        public boolean prepaid() {
            return plan.equals(PREPAID);
        }
    }

    /** Uploads from {@code uploadFrom} (inclusive) until {@code uploadUntil} (exclusive). */
    public record Window(Instant uploadFrom, Instant uploadUntil, Instant keepUntil) {}

    private final JdbcClient jdbc;
    private final AppProperties.Room rooms;
    private final AppProperties.Prepaid prepaid;

    public RoomPlans(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.rooms = properties.room();
        this.prepaid = properties.prepaid();
    }

    public Terms terms(UUID roomId) {
        return jdbc.sql("""
                        SELECT plan, prepaid_tier, event_date, upload_from, upload_until, keep_until,
                               coverage_ended_at, refund_grace_until
                          FROM rooms WHERE id = :id
                        """)
                .param("id", roomId)
                .query((rs, n) -> {
                    Date eventDate = rs.getDate("event_date");
                    return new Terms(
                            rs.getString("plan"),
                            rs.getString("prepaid_tier"),
                            eventDate == null ? null : eventDate.toLocalDate(),
                            Db.instant(rs, "upload_from"),
                            Db.instant(rs, "upload_until"),
                            Db.instant(rs, "keep_until"),
                            Db.instant(rs, "coverage_ended_at"),
                            Db.instant(rs, "refund_grace_until"));
                })
                .single();
    }

    /**
     * The event date of a prepaid room is fixed once a photo was completed in its event
     * gathering, taken out since or not; uploads never completed do not count. Before changing
     * the date, ask under the room lock: a completion holds it too.
     */
    public boolean eventHasPhotos(UUID roomId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM photos p
                                         JOIN gatherings g ON g.id = p.gathering_id
                                        WHERE p.room_id = :roomId AND g.is_event AND p.uploaded_at IS NOT NULL)
                        """)
                .param("roomId", roomId)
                .query(Boolean.class)
                .single();
    }

    /** How many members a room of this plan takes. Applies to new joins only. */
    public int memberCap(String plan, String prepaidTier) {
        return switch (plan) {
            case SUBSCRIPTION -> rooms.subscriptionMaxMembers();
            case PREPAID -> tierCap(prepaidTier);
            default -> rooms.freeMaxMembers();
        };
    }

    public int tierCap(String tier) {
        return switch (tier) {
            case TIER_SMALL -> prepaid.smallMaxMembers();
            case TIER_MEDIUM -> prepaid.mediumMaxMembers();
            case TIER_LARGE -> prepaid.largeMaxMembers();
            default -> throw new ApiException(ErrorCode.VALIDATION, "인원 단계를 골라 주세요.");
        };
    }

    /** The upload window and retention that follow from an event date. */
    public Window window(LocalDate eventDate) {
        Instant from = eventDate.minusDays(prepaid.uploadDaysBefore()).atStartOfDay(ZONE).toInstant();
        // Until the end of the last day, which is the start of the next one.
        Instant until = eventDate.plusDays(prepaid.uploadDaysAfter() + 1L).atStartOfDay(ZONE).toInstant();
        return new Window(from, until, until.plus(prepaid.retention()));
    }

    public static LocalDate today(Instant now) {
        return LocalDate.ofInstant(now, ZONE);
    }

    /** Refuses an upload into a prepaid room outside its upload period. */
    public static void requireUploadPeriod(Terms terms, Instant now) {
        if (now.isBefore(terms.uploadFrom())) {
            throw new ApiException(
                    ErrorCode.UPLOAD_NOT_OPEN_YET,
                    "아직 올리기 기간이 아니에요. "
                            + MONTH_DAY.format(today(terms.uploadFrom()))
                            + "부터 올릴 수 있어요.");
        }
        if (!now.isBefore(terms.uploadUntil())) {
            throw new ApiException(
                    ErrorCode.UPLOAD_PERIOD_OVER, "올리기 기간이 끝났어요. 이제 보기와 내려받기만 할 수 있어요.");
        }
    }
}
