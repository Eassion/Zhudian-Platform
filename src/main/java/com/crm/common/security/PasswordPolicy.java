package com.crm.common.security;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {
    public static final int MIN_LENGTH = 6;
    public static final int MAX_BYTES = 72;
    public static final String REQUIREMENTS = "密码需至少 " + MIN_LENGTH + " 个字符，UTF-8 编码最多 " + MAX_BYTES + " 字节";

    private PasswordPolicy() {}

    public static boolean isValid(String value) {
        return value != null && !value.isBlank()
                && value.codePointCount(0, value.length()) >= MIN_LENGTH
                && value.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
    }
}
