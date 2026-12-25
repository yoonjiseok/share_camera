package com.sharecamera.user;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.auth.ProviderUnlinkService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {

    public record UpdateMeRequest(String nickname, String profileColor, Boolean ageConfirmed) {}

    public record RegisterDeviceRequest(String platform, String pushToken) {}

    public record UnregisterDeviceRequest(String pushToken) {}

    private final UserService userService;
    private final ProviderUnlinkService unlinkService;

    public UserController(UserService userService, ProviderUnlinkService unlinkService) {
        this.userService = userService;
        this.unlinkService = unlinkService;
    }

    @GetMapping("/v1/me")
    public UserResponse me(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId) {
        return userService.get(userId);
    }

    @PatchMapping("/v1/me")
    public UserResponse updateMe(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @RequestBody UpdateMeRequest request) {
        return userService.update(userId, request.nickname(), request.profileColor(), request.ageConfirmed());
    }

    @DeleteMapping("/v1/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId) {
        userService.withdraw(userId);
        // After the withdrawal committed; a provider failure is retried later and never fails this request.
        unlinkService.attemptForUser(userId);
    }

    @PostMapping("/v1/devices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void registerDevice(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @RequestBody RegisterDeviceRequest request) {
        userService.registerDevice(userId, request.platform(), request.pushToken());
    }

    @DeleteMapping("/v1/devices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregisterDevice(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @RequestBody UnregisterDeviceRequest request) {
        userService.unregisterDevice(userId, request.pushToken());
    }
}
