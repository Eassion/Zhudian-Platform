package com.crm.auth;

import com.crm.common.security.PasswordPolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private static final String REFRESH_COOKIE = "CRM_REFRESH";
    private final AuthSessions sessions;

    AuthController(AuthSessions sessions) {
        this.sessions = sessions;
    }

    @GetMapping("/csrf")
    ResponseEntity<Map<String, String>> csrf(CsrfToken token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("headerName", token.getHeaderName(), "token", token.getToken()));
    }

    @PostMapping("/login")
    ResponseEntity<Access> login(@Valid @RequestBody Login input,
                                 @CookieValue(name = REFRESH_COOKIE, required = false) String refresh,
                                 HttpServletRequest request) {
        return sessionResponse(sessions.login(input.username().strip(), input.loginType() == null ? "ACCOUNT" : input.loginType(),
                input.password(), input.clientId(), refresh), request, false);
    }

    @PostMapping("/refresh")
    ResponseEntity<Access> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String refresh,
                                   HttpServletRequest request) {
        return sessionResponse(sessions.refresh(refresh), request, true);
    }

    @PostMapping("/first-login")
    ResponseEntity<Void> firstLogin(@AuthenticationPrincipal Long accountId, @Valid @RequestBody FirstLogin input,
                                    HttpServletRequest request) {
        sessions.finishFirstLogin(accountId, input.password());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request)).build();
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String refresh,
                                HttpServletRequest request) {
        sessions.revoke(refresh);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request)).build();
    }

    private ResponseEntity<Access> sessionResponse(Optional<AuthSessions.Tokens> tokens,
                                                  HttpServletRequest request, boolean clearOnFailure) {
        if (tokens.isEmpty()) {
            var response = ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore());
            if (clearOnFailure) response.header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request));
            return response.build();
        }
        var pair = tokens.get();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie(pair.refreshToken(), pair.refreshLifetime(), request))
                .body(new Access(pair.sessionId(), pair.username(), pair.accessToken(), pair.activationRequired()));
    }

    private String cookie(String value, Duration lifetime, HttpServletRequest request) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true).secure(request.isSecure()).sameSite("Strict")
                .path("/api/auth").maxAge(lifetime).build().toString();
    }

    record Login(@Pattern(regexp = "ACCOUNT|EMAIL|PHONE") String loginType,
                 @NotBlank @Size(max = 254) String username,
                 @NotBlank @Size(max = PasswordPolicy.MAX_BYTES) String password,
                 @Size(max = 255) String clientId) {}
    record FirstLogin(@NotBlank @Size(min = PasswordPolicy.MIN_LENGTH, max = PasswordPolicy.MAX_BYTES) String password) {}
    record Access(String sessionId, String username, String accessToken, boolean activationRequired) {}
}
