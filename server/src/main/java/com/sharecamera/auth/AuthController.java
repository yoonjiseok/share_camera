package com.sharecamera.auth;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/auth")
public class AuthController {

    /** @param authorizationCode Apple only, optional: lets the server revoke the app's tokens on withdrawal */
    public record LoginRequest(String provider, String token, String authorizationCode) {}

    public record RefreshRequest(String refreshToken) {}

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public AuthService.LoginResponse login(@RequestBody LoginRequest request) {
        return authService.login(request.provider(), request.token(), request.authorizationCode());
    }

    @PostMapping("/refresh")
    public AuthService.TokenPair refresh(@RequestBody RefreshRequest request) {
        return authService.refresh(request.refreshToken());
    }
}
