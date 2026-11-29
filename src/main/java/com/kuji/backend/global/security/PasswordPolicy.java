// 서버에서 강제하는 비밀번호 규칙. 앱 화면의 규칙(validatePasswordRules)과 같으며,
// 화면을 거치지 않고 API를 직접 호출해도 약한 비밀번호로 가입·변경할 수 없게 한다.
package com.kuji.backend.global.security;

import java.util.Locale;
import java.util.Set;

public final class PasswordPolicy {
    private static final Set<String> FORBIDDEN = Set.of("12345678", "password", "kuji1234", "qwertyui", "12341234");

    private PasswordPolicy() {}

    public static void validate(String password) {
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("비밀번호는 최소 8자 이상이어야 합니다.");
        }
        // bcrypt 는 72바이트까지만 비교하므로 그보다 긴 비밀번호는 받지 않는다.
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 64) {
            throw new IllegalArgumentException("비밀번호는 64자 이하로 입력해 주세요.");
        }
        if (FORBIDDEN.contains(password.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("보안에 취약한 흔한 비밀번호는 사용할 수 없습니다.");
        }
        int kinds = 0;
        if (password.chars().anyMatch(c -> c >= 'A' && c <= 'Z')) kinds++;
        if (password.chars().anyMatch(c -> c >= 'a' && c <= 'z')) kinds++;
        if (password.chars().anyMatch(Character::isDigit)) kinds++;
        if (password.chars().anyMatch(c -> "!@#$%^&*(),.?\":{}|<>".indexOf(c) >= 0)) kinds++;
        if (kinds < 3) {
            throw new IllegalArgumentException("영문 대/소문자, 숫자, 특수문자 중 3가지 이상을 조합해주세요.");
        }
    }
}
