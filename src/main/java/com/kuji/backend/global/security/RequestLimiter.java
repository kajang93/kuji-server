// 로그인 비밀번호 대입, 문자 발송 남용처럼 반복 요청으로 생기는 공격을 막는 메모리 기반 요청 제한기.
// 서버가 한 대인 현재 구조에 맞춘 구현이며, 서버를 여러 대로 늘리면 Redis 같은 공유 저장소로 옮겨야 한다.
package com.kuji.backend.global.security;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RequestLimiter {
    private static final int MAX_KEYS = 50_000;

    private record Window(long startMillis, int count) {}

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final Clock clock;

    public RequestLimiter() { this(Clock.systemUTC()); }

    RequestLimiter(Clock clock) { this.clock = clock; }

    /** 요청 1회를 세고, 기간 안에 max 회를 넘으면 429로 막는다. */
    public void acquire(String key, int max, Duration window, String message) {
        if (count(key, window, true) > max) throw tooMany(message);
    }

    /** 이미 실패가 max 회 이상 쌓였는지 확인만 한다 (로그인 시도 전 검사). */
    public void checkNotBlocked(String key, int max, Duration window, String message) {
        if (count(key, window, false) >= max) throw tooMany(message);
    }

    /** 실패 1회를 기록한다. */
    public void recordFailure(String key, Duration window) { count(key, window, true); }

    /** 성공하면 실패 기록을 지운다. */
    public void reset(String key) { windows.remove(key); }

    private int count(String key, Duration window, boolean increment) {
        long now = clock.millis();
        if (windows.size() > MAX_KEYS) windows.entrySet().removeIf(e -> now - e.getValue().startMillis() > Duration.ofDays(1).toMillis());
        Window updated = windows.compute(key, (k, current) -> {
            if (current == null || now - current.startMillis() >= window.toMillis()) {
                return increment ? new Window(now, 1) : null;
            }
            return increment ? new Window(current.startMillis(), current.count() + 1) : current;
        });
        return updated == null ? 0 : updated.count();
    }

    private static ResponseStatusException tooMany(String message) {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
    }
}
