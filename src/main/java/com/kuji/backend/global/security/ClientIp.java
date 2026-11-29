// 요청한 사용자의 IP를 구한다.
// 우리 nginx 는 X-Forwarded-For 끝에 실제 접속 IP를 덧붙이므로(proxy_add_x_forwarded_for) 마지막 값을 쓴다.
// 첫 번째 값은 사용자가 임의로 넣을 수 있어, 그것을 믿으면 요청 제한을 IP 위조로 우회할 수 있다.
package com.kuji.backend.global.security;

import jakarta.servlet.http.HttpServletRequest;

public final class ClientIp {
    private ClientIp() {}

    public static String of(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        // 같은 서버의 nginx(루프백·사설망)를 거친 요청일 때만 전달 헤더를 믿는다. 외부에서 바로 온 요청의 헤더는 무시한다.
        if (!isTrustedProxy(peer)) return peer;
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] hops = forwarded.split(",");
            String last = hops[hops.length - 1].trim();
            if (!last.isEmpty() && last.length() <= 64) return last;
        }
        return peer;
    }

    private static boolean isTrustedProxy(String address) {
        if (address == null) return false;
        return address.equals("127.0.0.1") || address.equals("0:0:0:0:0:0:0:1") || address.equals("::1")
                || address.startsWith("10.") || address.startsWith("192.168.") || address.matches("172\\.(1[6-9]|2[0-9]|3[01])\\..*");
    }
}
