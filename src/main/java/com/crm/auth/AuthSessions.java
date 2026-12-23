package com.crm.auth;

import com.crm.common.exception.ApiErrors;
import com.crm.common.security.PasswordPolicy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;

@Service
public class AuthSessions {
    private static final Duration ACCESS_LIFETIME = Duration.ofMinutes(15);
    private static final Duration SESSION_LIFETIME = Duration.ofDays(7);
    private static final SecureRandom RANDOM = new SecureRandom();

    // 有初始密码的待激活账号只能取得改密权限。
    private static final String LOGIN_CONDITION = """
            e.employment_status = 'ACTIVE' AND a.password_hash IS NOT NULL
            AND ((a.status = 'ACTIVE' AND a.activated) OR (a.status = 'PENDING' AND NOT a.activated))
            """;
    private static final String LOGIN_ACCOUNT =
            " FROM iam_account a JOIN org_employee e ON e.account_id = a.id WHERE " + LOGIN_CONDITION;

    private final JdbcClient jdbc;
    private final PasswordEncoder passwords;
    private final String dummyHash;

    AuthSessions(JdbcClient jdbc, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(randomToken());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Tokens> login(String identifier, String loginType, String password,
                                  String clientId, String previousRefresh) {
        String lookup = switch (loginType) {
            case "EMAIL" -> " AND e.email = ?";
            case "PHONE" -> " AND a.login_phone = ?";
            default -> " AND a.login_name = ?";
        };
        if ("PHONE".equals(loginType)) identifier = LoginPhone.normalize(identifier);
        var account = jdbc.sql("SELECT a.id, a.login_name, a.password_hash, a.activated " + LOGIN_ACCOUNT
                        + lookup + " FOR UPDATE")
                .param(identifier).query((row, index) -> new Credentials(row.getLong("id"),
                        row.getString("login_name"), row.getString("password_hash"), !row.getBoolean("activated"))).optional();
        if (password.getBytes(StandardCharsets.UTF_8).length > PasswordPolicy.MAX_BYTES
                || !passwords.matches(password, account.map(Credentials::passwordHash).orElse(dummyHash))
                || account.isEmpty()) {
            return Optional.empty();
        }

        var now = now();
        var expires = now.plus(SESSION_LIFETIME);
        jdbc.sql("DELETE FROM iam_session WHERE expires_at <= ?").param(now).update();
        revoke(previousRefresh);

        var keys = new GeneratedKeyHolder();
        var actor = account.get();
        jdbc.sql("UPDATE iam_account SET login_type = ?, client_id = ?, last_login_at = UTC_TIMESTAMP(6) WHERE id = ?")
                .params(loginType, clientId, actor.id()).update();
        jdbc.sql("INSERT INTO iam_session (account_id, expires_at) VALUES (?, ?)")
                .params(actor.id(), expires).update(keys, "id");
        return Optional.of(issue(keys.getKey().longValue(), actor.username(), now, expires, actor.activationRequired()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Tokens> refresh(String refreshToken) {
        if (!hasTokenShape(refreshToken)) return Optional.empty();
        var hash = digest(refreshToken);
        var sessionId = sessionFor(hash);
        if (sessionId.isEmpty()) return Optional.empty();

        long id = sessionId.get();
        var session = jdbc.sql("SELECT account_id, expires_at FROM iam_session WHERE id = ? FOR UPDATE")
                .param(id).query((row, index) -> new Session(row.getLong("account_id"),
                        row.getObject("expires_at", LocalDateTime.class))).optional();
        var now = now();
        if (session.isEmpty() || !session.get().expiresAt().isAfter(now)) return Optional.empty();

        int claimed = jdbc.sql("UPDATE iam_session_token SET refresh_used = TRUE WHERE refresh_hash = ? AND refresh_used = FALSE")
                .param(hash).update();
        if (claimed == 0) {
            deleteSession(id);
            return Optional.empty();
        }

        var current = session.get();
        var actor = jdbc.sql("SELECT a.id, a.login_name, NOT a.activated AS activation_required " + LOGIN_ACCOUNT + " AND a.id = ?")
                .param(current.accountId()).query(Actor.class).optional();
        if (actor.isEmpty()) {
            deleteSession(id);
            return Optional.empty();
        }
        return Optional.of(issue(id, actor.get().loginName(), now, current.expiresAt(), actor.get().activationRequired()));
    }

    public Optional<Actor> authenticate(String accessToken) {
        if (!hasTokenShape(accessToken)) return Optional.empty();
        return jdbc.sql("""
                SELECT a.id, a.login_name, NOT a.activated AS activation_required
                FROM iam_session_token t
                JOIN iam_session s ON s.id = t.session_id
                JOIN iam_account a ON a.id = s.account_id
                JOIN org_employee e ON e.account_id = a.id
                WHERE t.access_hash = ? AND t.access_expires_at > UTC_TIMESTAMP(6)
                  AND s.expires_at > UTC_TIMESTAMP(6)
                """ + " AND " + LOGIN_CONDITION).param(digest(accessToken)).query(Actor.class).optional();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void finishFirstLogin(long accountId, String password) {
        if (!PasswordPolicy.isValid(password)) throw ApiErrors.badRequest(PasswordPolicy.REQUIREMENTS);
        String initial = jdbc.sql("""
                SELECT a.password_hash FROM iam_account a JOIN org_employee e ON e.account_id=a.id
                WHERE a.id=? AND a.status='PENDING' AND NOT a.activated AND e.employment_status='ACTIVE'
                    AND a.password_hash IS NOT NULL FOR UPDATE
                """).param(accountId).query(String.class).optional()
                .orElseThrow(() -> ApiErrors.conflict("账号已激活或不可用"));
        if (passwords.matches(password, initial)) throw ApiErrors.badRequest("新密码不能与初始密码相同");
        jdbc.sql("""
                UPDATE iam_account SET password_hash=?,activated_at=UTC_TIMESTAMP(6),status='ACTIVE'
                WHERE id=?
                """).params(passwords.encode(password), accountId).update();
        // 初始密码签发的所有会话都不能随账号状态变化而获得业务权限。
        revokeAccount(accountId);
    }

    public void revoke(String refreshToken) {
        if (hasTokenShape(refreshToken)) sessionFor(digest(refreshToken)).ifPresent(this::deleteSession);
    }

    public void revokeAccount(long accountId) {
        jdbc.sql("DELETE FROM iam_session WHERE account_id = ?").param(accountId).update();
    }

    public void revokeEmployee(long employeeId) {
        jdbc.sql("DELETE FROM iam_session WHERE account_id = (SELECT account_id FROM org_employee WHERE id = ?)")
                .param(employeeId).update();
    }

    private Optional<Long> sessionFor(byte[] refreshHash) {
        return jdbc.sql("SELECT session_id FROM iam_session_token WHERE refresh_hash = ?")
                .param(refreshHash).query(Long.class).optional();
    }

    private void deleteSession(long id) {
        jdbc.sql("DELETE FROM iam_session WHERE id = ?").param(id).update();
    }

    private Tokens issue(long sessionId, String username, LocalDateTime now, LocalDateTime sessionExpiry,
                         boolean activationRequired) {
        String access = randomToken();
        String refresh = randomToken();
        jdbc.sql("""
                INSERT INTO iam_session_token (refresh_hash, access_hash, session_id, access_expires_at)
                VALUES (?, ?, ?, ?)
                """).params(digest(refresh), digest(access), sessionId, now.plus(ACCESS_LIFETIME)).update();
        return new Tokens(Long.toString(sessionId), username, access, refresh, Duration.between(now, sessionExpiry),
                activationRequired);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean hasTokenShape(String token) {
        return token != null && token.length() == 43 && token.matches("[A-Za-z0-9_-]+");
    }

    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Credentials(long id, String username, String passwordHash, boolean activationRequired) {}
    public record Actor(long id, String loginName, boolean activationRequired) {}
    private record Session(long accountId, LocalDateTime expiresAt) {}

    public record Tokens(String sessionId, String username, String accessToken, String refreshToken,
                         Duration refreshLifetime, boolean activationRequired) {}
}
