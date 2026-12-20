package com.crm.auth;

public final class LoginPhone {
    private LoginPhone() {}

    // 大陆手机号统一为带国家码的 E.164 形式，其他地区需显式带 + 和国家码。
    public static String normalize(String value) {
        if (value == null) return null;
        String number = value.strip().replaceAll("[ ()-]", "");
        if (number.matches("1[3-9][0-9]{9}")) return "+86" + number;
        return number.matches("\\+[1-9][0-9]{7,14}") ? number : null;
    }
}
