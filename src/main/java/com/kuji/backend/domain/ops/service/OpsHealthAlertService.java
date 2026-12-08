// 서버 시작 직후와 매일 아침에 핵심 연동 설정·자동 작업 결과를 점검해 문제가 있으면 슬랙으로 알립니다.
package com.kuji.backend.domain.ops.service;

import com.google.firebase.FirebaseApp;
import com.kuji.backend.global.infra.ExternalApiHttpClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class OpsHealthAlertService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private final JdbcTemplate jdbcTemplate;
    private final ObjectProvider<BuildProperties> buildProperties;
    private final RestTemplate restTemplate = ExternalApiHttpClient.createRestTemplate();

    @Value("${slack.webhook-url:mock}")
    private String slackWebhookUrl;
    @Value("${threads.enabled:true}")
    private boolean threadsEnabled;
    @Value("${threads.access-token:mock}")
    private String threadsAccessToken;
    @Value("${portone.api-secret:}")
    private String portoneApiSecret;
    @Value("${gemini.api-key:mock}")
    private String geminiApiKey;

    /** 배포·재시작 때마다 버전과 누락된 설정을 알려 잘못된 파일이 올라간 것을 바로 알아챌 수 있게 합니다. */
    @EventListener(ApplicationReadyEvent.class)
    public void reportStartup() {
        List<String> missing = missingSettings();
        String header = missing.isEmpty()
                ? "✅ 서버 시작 · 버전 " + revision() + "\n핵심 연동 설정 정상"
                : "🚨 서버 시작 · 버전 " + revision() + "\n아래 설정이 빠진 채로 시작했습니다. 해당 기능이 동작하지 않습니다.";
        notifySlack(header, missing);
    }

    /** 9시 자동 게시·리포트가 끝난 뒤 실제 결과가 DB에 남았는지 확인합니다. */
    @Scheduled(cron = "0 30 9 * * *", zone = "Asia/Seoul")
    public void checkDailyJobs() {
        List<String> problems = new ArrayList<>(missingSettings());
        LocalDate today = LocalDate.now(ZONE);
        try {
            if (threadsEnabled) {
                List<String> states = jdbcTemplate.queryForList(
                        "SELECT state FROM threads_daily_publication WHERE publish_date = ?", String.class, Date.valueOf(today));
                if (states.isEmpty()) {
                    problems.add("Threads 오늘 글이 게시되지 않았습니다 (9시 자동 게시 기록 없음)");
                } else if (states.stream().noneMatch("COMPLETE"::equals)) {
                    problems.add("Threads 오늘 글이 완료되지 않았습니다 (상태 " + String.join(", ", states) + ")");
                }
            }
            Long visits = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(SUM(event_count), 0) FROM signup_funnel_daily WHERE metric_date = ? AND event_name = 'LANDING_VIEW'",
                    Long.class, Date.valueOf(today.minusDays(1)));
            if (visits == null || visits == 0) {
                problems.add("어제 방문 집계가 0건입니다 (방문 수집 API 확인 필요)");
            }
        } catch (Exception e) {
            log.warn("[운영 점검] 일일 점검 조회 실패. 오류 유형={}", e.getClass().getSimpleName());
            problems.add("일일 점검 조회 실패 (" + e.getClass().getSimpleName() + ")");
        }
        if (!problems.isEmpty()) {
            notifySlack("🚨 아침 운영 점검 · 버전 " + revision() + "\n확인이 필요한 항목이 있습니다.", problems);
        }
    }

    private List<String> missingSettings() {
        List<String> missing = new ArrayList<>();
        if (threadsEnabled && !configured(threadsAccessToken)) missing.add("Threads 자동 게시 (Threads 토큰)");
        if (FirebaseApp.getApps().isEmpty()) missing.add("푸시 알림 (Firebase 서비스 계정)");
        if (!configured(portoneApiSecret)) missing.add("카드 결제 (포트원 API 비밀키)");
        if (!configured(geminiApiKey)) missing.add("운영 리포트 AI 요약 (Gemini 키)");
        return missing;
    }

    private String revision() {
        BuildProperties properties = buildProperties.getIfAvailable();
        String revision = properties == null ? null : properties.get("revision");
        return revision == null || revision.isBlank() ? "확인 불가" : revision;
    }

    private void notifySlack(String header, List<String> items) {
        StringBuilder message = new StringBuilder(header);
        items.forEach(item -> message.append("\n• ").append(item));
        if (!configured(slackWebhookUrl)) {
            log.warn("[운영 점검] 슬랙 웹훅이 없어 알림을 보내지 못했습니다. {}", message);
            return;
        }
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            var response = restTemplate.postForEntity(slackWebhookUrl, new HttpEntity<>(Map.of("text", message.toString()), headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful() || !"ok".equals(response.getBody())) {
                throw new IllegalStateException("슬랙 수신 확인을 받지 못했습니다.");
            }
            log.info("[운영 점검] 슬랙 알림 전송 완료 (항목 {}건)", items.size());
        } catch (Exception e) {
            log.warn("[운영 점검] 슬랙 알림 전달 실패. 오류 유형={}", e.getClass().getSimpleName());
        }
    }

    private boolean configured(String value) {
        return value != null && !value.isBlank() && !"mock".equalsIgnoreCase(value.trim());
    }
}
