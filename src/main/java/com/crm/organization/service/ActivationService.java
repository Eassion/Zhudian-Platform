package com.crm.organization.service;

import com.crm.auth.LoginPhone;
import com.crm.common.exception.ApiErrors;
import com.crm.common.security.PasswordPolicy;
import com.crm.organization.dto.EmployeeRequests.Activation;
import com.crm.organization.dto.EmployeeRequests.Channel;
import com.crm.organization.repository.RoleRepository;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

import static com.crm.organization.service.OrganizationAccess.ACCOUNT_MANAGE;

@Service
@EnableScheduling
public class ActivationService {
    private static final Logger log = LoggerFactory.getLogger(ActivationService.class);
    static final int LIFETIME = 1800;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcClient jdbc;
    private final OrganizationWrites writes;
    private final OrganizationAccess access;
    private final EmployeeService employees;
    private final EmployeeAccounts accounts;
    private final RoleRepository roles;
    private final ActivationDelivery delivery;
    private final PasswordEncoder passwords;

    ActivationService(JdbcClient jdbc, OrganizationWrites writes, OrganizationAccess access, EmployeeService employees,
                      EmployeeAccounts accounts, RoleRepository roles, ActivationDelivery delivery, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.writes = writes;
        this.access = access;
        this.employees = employees;
        this.accounts = accounts;
        this.roles = roles;
        this.delivery = delivery;
        this.passwords = passwords;
    }

    private static final String ELIGIBLE = """
            FROM iam_account a JOIN org_employee e ON e.account_id=a.id
            WHERE a.status='PENDING' AND NOT a.activated AND a.password_hash IS NULL AND e.employment_status='ACTIVE'
            """;
    private record Recipient(long account, String email, String phone) {
        String address(Channel channel) { return channel == Channel.EMAIL ? email : LoginPhone.normalize(phone); }
    }
    record Job(long id, Channel channel, String masked) {}
    public record Result(Channel channel, String destination, int expiresIn, boolean sent) {}

    public Result invite(String login, long id, Channel channel) {
        var job = writes.runIdentityChange(() -> {
            long actor = access.employeeId(login);
            access.requireCompany(actor, ACCOUNT_MANAGE);
            employees.requireEmployee(id);
            employees.checkAdministratorEdit(actor, id);
            access.requireDelegable(actor, roles.findAssignedPermissions(id));
            return enqueue(id, channel);
        });
        return new Result(channel, job.masked, LIFETIME, dispatch(job.id));
    }

    Job enqueue(long id, Channel channel) {
        Recipient recipient = jdbc.sql("SELECT a.id AS account,e.email,e.phone " + ELIGIBLE + " AND e.id=? FOR UPDATE")
                .param(id).query(Recipient.class).optional().orElseThrow(() -> ApiErrors.conflict("仅在职且待激活的账号可发送邀请"));
        String address = recipient.address(channel);
        if (address == null || (channel == Channel.EMAIL && address.indexOf('@') < 1)) {
            throw ApiErrors.badRequest("员工缺少有效的接收地址");
        }
        if (!delivery.available(channel)) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "未配置可用的激活渠道");
        if (jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM iam_activation_invitation WHERE account_id=? AND channel=?
                    AND created_at>UTC_TIMESTAMP(6)-INTERVAL 60 SECOND)
                """).params(recipient.account, channel.name()).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "请在上次邀请 60 秒后重试");
        }
        accounts.invalidate(recipient.account);
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO iam_activation_invitation(account_id,channel,destination_hash,next_attempt_at)
                VALUES(?,?,?,UTC_TIMESTAMP(6))
                """).params(recipient.account, channel.name(), digest(address)).update(keys, "id");
        String masked = channel == Channel.EMAIL ? address.charAt(0) + "***" + address.substring(address.lastIndexOf('@'))
                : EmployeeQueries.maskPhone(address);
        return new Job(keys.getKey().longValue(), channel, masked);
    }

    private record Attempt(Channel channel, String destination, String token) {}
    private record Invitation(long id, long accountId, Channel channel, byte[] destinationHash) {}
    private static final String OPEN = """
            SELECT id,account_id,channel,destination_hash FROM iam_activation_invitation
            WHERE used_at IS NULL AND revoked_at IS NULL
            """;

    private String address(Invitation invitation) {
        Recipient recipient = jdbc.sql("SELECT a.id AS account,e.email,e.phone " + ELIGIBLE + " AND a.id=? FOR UPDATE")
                .param(invitation.accountId).query(Recipient.class).optional().orElse(null);
        String value = recipient == null ? null : recipient.address(invitation.channel);
        return value != null && MessageDigest.isEqual(digest(value), invitation.destinationHash) ? value : null;
    }

    // 事务内认领，提交后访问网关。发送中断时租约到期后由任一实例重试并轮换凭证。
    private Attempt claim(long id) {
        Invitation invitation = jdbc.sql(OPEN + " AND id=? AND next_attempt_at<=UTC_TIMESTAMP(6) FOR UPDATE")
                .param(id).query(Invitation.class).optional().orElse(null);
        if (invitation == null) return null;
        String destination = address(invitation);
        if (destination == null) {
            jdbc.sql("UPDATE iam_activation_invitation SET next_attempt_at=NULL,revoked_at=UTC_TIMESTAMP(6) WHERE id=?")
                    .param(id).update();
            return null;
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("""
                UPDATE iam_activation_invitation SET token_hash=?,expires_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)),
                  next_attempt_at=IF(attempts<2,UTC_TIMESTAMP(6)+INTERVAL 1 MINUTE,NULL),attempts=attempts+1 WHERE id=?
                """).params(digest(token), LIFETIME, id).update();
        return new Attempt(invitation.channel, destination, token);
    }

    boolean dispatch(long id) {
        // 建档及任务已提交。短暂的数据库或锁冲突交由定时任务处理，避免客户端重复建档。
        try {
            return deliver(id);
        } catch (DataAccessException | ResponseStatusException ex) {
            log.warn("激活邀请 {} 暂未确认投递结果，等待重试", id);
            return false;
        }
    }

    private boolean deliver(long id) {
        var attempt = writes.runIdentityChange(() -> claim(id));
        if (attempt == null) return false;
        boolean sent = delivery.send(attempt.channel, attempt.destination, attempt.token);
        String update = sent ? "sent_at=UTC_TIMESTAMP(6),next_attempt_at=NULL" : "token_hash=NULL,expires_at=NULL";
        int updated = jdbc.sql("UPDATE iam_activation_invitation SET " + update
                        + " WHERE id=? AND token_hash=? AND revoked_at IS NULL AND used_at IS NULL")
                .params(id, digest(attempt.token)).update();
        return sent && updated == 1;
    }

    @Scheduled(initialDelay = 15000, fixedDelay = 15000)
    public void retry() {
        jdbc.sql("""
                SELECT id FROM iam_activation_invitation WHERE next_attempt_at<=UTC_TIMESTAMP(6)
                ORDER BY next_attempt_at LIMIT 20
                """).query(Long.class).list().forEach(this::dispatch);
    }

    public void activate(Activation input) {
        if (!PasswordPolicy.isValid(input.password())) throw ApiErrors.badRequest("密码需至少 12 个字符，最多 72 字节");
        byte[] hash = digest(input.activationToken());
        String lookup = OPEN + " AND token_hash=? AND expires_at>UTC_TIMESTAMP(6)";
        if (jdbc.sql(lookup).param(hash).query(Invitation.class).optional().isEmpty()) throw invalid();
        String password = passwords.encode(input.password());
        writes.runIdentityChange(() -> {
            Invitation invitation = jdbc.sql(lookup + " FOR UPDATE").param(hash).query(Invitation.class)
                    .optional().orElseThrow(ActivationService::invalid);
            if (address(invitation) == null) throw invalid();
            if (jdbc.sql("""
                    UPDATE iam_activation_invitation SET used_at=UTC_TIMESTAMP(6),next_attempt_at=NULL
                    WHERE id=? AND used_at IS NULL AND revoked_at IS NULL AND expires_at>UTC_TIMESTAMP(6)
                    """).param(invitation.id).update() != 1) throw invalid();
            if (jdbc.sql("""
                    UPDATE iam_account SET password_hash=?,activated_at=UTC_TIMESTAMP(6),status='ACTIVE'
                    WHERE id=? AND status='PENDING' AND NOT activated AND password_hash IS NULL
                    """).params(password, invitation.accountId).update() != 1) throw invalid();
            accounts.invalidate(invitation.accountId);
            return null;
        });
    }

    private static ResponseStatusException invalid() {
        return ApiErrors.badRequest("激活凭证不可用");
    }

    private static byte[] digest(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
