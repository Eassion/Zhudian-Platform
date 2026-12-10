package com.crm.common.security;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {
    private PasswordPolicy() {}

    public static boolean isValid(String value) {
        return value != null && !value.isBlank()
                && value.length() >= 12 && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
