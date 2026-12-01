package com.vesanrebackend.controller.auth;

import com.vesanrebackend.dto.auth.LoginRequest;
import com.vesanrebackend.dto.auth.LoginResponse;
import com.vesanrebackend.dto.auth.RegisterRequest;
import com.vesanrebackend.dto.auth.UserProfileResponse;
import com.vesanrebackend.service.auth.AuthService;
import com.vesanrebackend.security.JwtService;
import com.vesanrebackend.security.RevokedTokens;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final JwtService jwtService;
    private final RevokedTokens revokedTokens;

    public AuthController(AuthService authService, JwtService jwtService, RevokedTokens revokedTokens) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.revokedTokens = revokedTokens;
    }

    @PostMapping("/register")
    public ResponseEntity<UserProfileResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        return jwtService.issue(authService.login(request));
    }

    // Revokes only the presented token: the user's other devices stay logged in.
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal Jwt jwt) {
        revokedTokens.revoke(jwt);
        return ResponseEntity.noContent().build();
    }
}
