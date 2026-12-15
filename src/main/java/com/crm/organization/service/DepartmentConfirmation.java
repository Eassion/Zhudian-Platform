package com.crm.organization.service;

import com.crm.common.exception.ApiErrors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;

@Component
class DepartmentConfirmation {
    private final SecretKeySpec key;
    private final JsonMapper json;

    DepartmentConfirmation(JsonMapper json, @Value("${CRM_DEPARTMENT_CONFIRMATION_KEY:}") String secret) {
        this.json = json;
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isBlank()) {
            bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
        } else if (bytes.length < 32) {
            throw new IllegalArgumentException("CRM_DEPARTMENT_CONFIRMATION_KEY 至少需要 32 字节");
        }
        key = new SecretKeySpec(bytes, "HmacSHA256");
    }

    String issue(Object state) {
        return sign(Instant.now().getEpochSecond() + 300, state);
    }

    void verify(String confirmation, Object state) {
        if (confirmation == null || !confirmation.matches("[0-9]{10}\\.[a-zA-Z0-9_-]{43}")) {
            throw ApiErrors.conflict("请先查看影响范围并确认操作");
        }
        long expires = Long.parseLong(confirmation.substring(0, 10));
        if (expires <= Instant.now().getEpochSecond() || !MessageDigest.isEqual(
                confirmation.getBytes(StandardCharsets.US_ASCII), sign(expires, state).getBytes(StandardCharsets.US_ASCII))) {
            throw ApiErrors.conflict("预览已过期或相关数据已变化，请重新预览");
        }
    }

    private String sign(long expires, Object state) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            byte[] bytes = mac.doFinal(json.writeValueAsBytes(new Object[]{expires, state}));
            return expires + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
