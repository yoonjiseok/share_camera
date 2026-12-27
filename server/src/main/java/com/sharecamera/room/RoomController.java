package com.sharecamera.room;

import com.sharecamera.auth.AuthInterceptor;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RoomController {

    public record RoomNameRequest(String name) {}

    public record RoomListResponse(List<RoomResponse> rooms) {}

    private final RoomService roomService;
    private final RoomDeletionService deletionService;

    public RoomController(RoomService roomService, RoomDeletionService deletionService) {
        this.deletionService = deletionService;
        this.roomService = roomService;
    }

    @PostMapping("/v1/rooms")
    public RoomResponse create(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @RequestBody RoomNameRequest request) {
        return roomService.create(userId, request.name());
    }

    @GetMapping("/v1/rooms")
    public RoomListResponse list(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId) {
        return new RoomListResponse(roomService.list(userId));
    }

    @GetMapping("/v1/rooms/{roomId}")
    public RoomDetailResponse detail(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return roomService.detail(userId, roomId);
    }

    @GetMapping("/v1/rooms/{roomId}/members")
    public MemberPage members(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestParam(name = "q", required = false) String query,
            @RequestParam(name = "sort", required = false) String sort,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return roomService.members(userId, roomId, query, sort, cursor, limit);
    }

    @PatchMapping("/v1/rooms/{roomId}")
    public RoomResponse rename(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody RoomNameRequest request) {
        return roomService.rename(userId, roomId, request.name());
    }

    @DeleteMapping("/v1/rooms/{roomId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        deletionService.delete(userId, roomId);
    }

    @PostMapping("/v1/rooms/{roomId}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        roomService.leave(userId, roomId);
    }
}
