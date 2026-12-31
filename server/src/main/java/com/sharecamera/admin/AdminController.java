package com.sharecamera.admin;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorResponse;
import com.sharecamera.payment.Payment;
import com.sharecamera.payment.Payments;
import com.sharecamera.payment.RefundRefusedException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's API. Not under /v1, not forwarded by the reverse proxy, and guarded by
 * {@link AdminFilter}; not part of openapi.yaml, which is the web page's contract.
 */
@RestController
@RequestMapping("/admin")
public class AdminController {

    public record ReasonRequest(String reason) {}

    public record RoomRequest(UUID roomId) {}

    public record NoteRequest(String note) {}

    public record RefundRequest(Boolean force, String reason) {}

    public record PaymentList(List<Payments.Listed> payments) {}

    private final AdminQueries queries;
    private final AdminActions actions;
    private final Payments payments;

    public AdminController(AdminQueries queries, AdminActions actions, Payments payments) {
        this.queries = queries;
        this.actions = actions;
        this.payments = payments;
    }

    @GetMapping("/stats")
    public AdminQueries.Stats stats() {
        return queries.stats();
    }

    @GetMapping("/rooms")
    public AdminQueries.RoomList rooms(@RequestParam(required = false) String query) {
        return queries.findRooms(query);
    }

    @GetMapping("/rooms/{roomId}")
    public AdminQueries.RoomView room(
            @PathVariable UUID roomId, @RequestParam(defaultValue = "false") boolean members) {
        return queries.room(roomId, members);
    }

    @PostMapping("/rooms/{roomId}/delete")
    public AdminActions.RoomDeleted deleteRoom(@PathVariable UUID roomId) {
        return actions.deleteRoom(roomId);
    }

    @GetMapping("/users/{userId}")
    public AdminQueries.UserView user(@PathVariable UUID userId) {
        return queries.user(userId);
    }

    @PostMapping("/users/{userId}/remove-photos")
    public AdminActions.Removed removePhotosOf(
            @PathVariable UUID userId, @RequestBody(required = false) RoomRequest request) {
        return actions.removePhotosOf(userId, request == null ? null : request.roomId());
    }

    @PostMapping("/users/{userId}/delete")
    public AdminActions.UserDeleted deleteUser(@PathVariable UUID userId) {
        return actions.deleteUser(userId);
    }

    @PostMapping("/users/{userId}/sessions/revoke")
    public AdminActions.SessionsRevoked revokeSessions(@PathVariable UUID userId) {
        return actions.revokeSessions(userId);
    }

    @GetMapping("/photos/{photoId}")
    public AdminQueries.PhotoView photo(
            @PathVariable UUID photoId, @RequestParam(defaultValue = "false") boolean view) {
        return queries.photo(photoId, view);
    }

    @PostMapping("/photos/{photoId}/remove")
    public AdminActions.Removed removePhoto(@PathVariable UUID photoId, @RequestBody ReasonRequest request) {
        return actions.removePhoto(photoId, request.reason());
    }

    @GetMapping("/reports")
    public AdminQueries.ReportPage reports(
            @RequestParam(defaultValue = "open") String status,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit) {
        return queries.reports(status, cursor, limit);
    }

    @PostMapping("/reports/{reportId}/resolve")
    public AdminActions.ReportResolved resolve(@PathVariable UUID reportId, @RequestBody NoteRequest request) {
        return actions.resolveReport(reportId, request.note());
    }

    /** The newest 100 of a room or of a payer. */
    @GetMapping("/payments")
    public PaymentList payments(
            @RequestParam(required = false) UUID roomId, @RequestParam(required = false) UUID payerId) {
        if (roomId == null && payerId == null) {
            throw new ApiException(ErrorCode.VALIDATION, "roomId나 payerId를 넣어 주세요.");
        }
        return new PaymentList(payments.list(roomId, payerId, Db.now()));
    }

    @PostMapping("/payments/{paymentId}/refund")
    public Payment refund(@PathVariable UUID paymentId, @RequestBody RefundRequest request) {
        return actions.refund(paymentId, Boolean.TRUE.equals(request.force()), request.reason());
    }

    /** The operator is told which rule of the refund policy said no. */
    @ExceptionHandler(RefundRefusedException.class)
    public ResponseEntity<ErrorResponse> refused(RefundRefusedException e) {
        return ResponseEntity.status(e.code().status()).body(new ErrorResponse(e.reason(), e.getMessage()));
    }
}
