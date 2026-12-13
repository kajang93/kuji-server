package com.kuji.backend.domain.payment.service;

import com.kuji.backend.domain.member.entity.Member;
import com.kuji.backend.domain.member.entity.PointHistory;
import com.kuji.backend.domain.member.enums.PointType;
import com.kuji.backend.domain.member.repository.MemberRepository;
import com.kuji.backend.domain.member.repository.PointHistoryRepository;
import com.kuji.backend.domain.payment.dto.ChargeConfirmRequest;
import com.kuji.backend.domain.payment.dto.ChargeConfirmResponse;
import com.kuji.backend.domain.payment.dto.ChargePrepareRequest;
import com.kuji.backend.domain.payment.dto.ChargePrepareResponse;
import com.kuji.backend.domain.payment.dto.PointHistoryResponse;
import com.kuji.backend.domain.payment.entity.Payment;
import com.kuji.backend.domain.payment.entity.PaymentSession;
import com.kuji.backend.domain.payment.enums.PaymentStatus;
import com.kuji.backend.domain.payment.enums.SessionStatus;
import com.kuji.backend.domain.payment.enums.SessionType;
import com.kuji.backend.domain.payment.repository.PaymentRepository;
import com.kuji.backend.domain.payment.repository.PaymentSessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class PointService {

    // 충전 한도: 1회 100만원, 보유 포인트 200만P (선불 충전 잔액 관리 기준)
    static final int MAX_CHARGE_PER_ORDER = 1_000_000;
    static final int MAX_POINT_BALANCE = 2_000_000;


    private static final Logger businessLogger = LoggerFactory.getLogger("BUSINESS_LOGGER");

    private final MemberRepository memberRepository;
    private final PointHistoryRepository pointHistoryRepository;
    private final PaymentSessionRepository paymentSessionRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentRecoveryService paymentRecoveryService;

    /**
     * 포인트 충전 준비 (결제 세션 생성)
     * - orderId를 발급하고 결제 대기열에 등록합니다.
     */
    public ChargePrepareResponse prepareCharge(Long memberId, ChargePrepareRequest request) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 회원입니다."));

        if (request.getAmount() == null || request.getAmount() < 1000) {
            throw new IllegalArgumentException("최소 충전 금액은 1,000원입니다.");
        }
        if (request.getAmount() > MAX_CHARGE_PER_ORDER) {
            throw new IllegalArgumentException("1회 충전 한도는 1,000,000원입니다.");
        }
        long afterCharge = (long) member.getPoint() + request.getAmount() + calculateBonusPoints(request.getAmount());
        if (afterCharge > MAX_POINT_BALANCE) {
            throw new IllegalArgumentException(String.format("포인트는 최대 %,d P까지 보유할 수 있습니다. 지금은 %,d원까지 충전할 수 있어요.",
                    MAX_POINT_BALANCE, Math.max(0, MAX_POINT_BALANCE - member.getPoint())));
        }

        // 한국결제네트웍스 결제창은 주문번호를 영문·숫자 32자 이하로만 받는다.
        String orderId = "CHARGE" + UUID.randomUUID().toString().replace("-", "").substring(0, 26);
        int bonusPoints = calculateBonusPoints(request.getAmount());

        PaymentSession session = PaymentSession.builder()
                .member(member)
                .board(null)   // 포인트 충전이므로 쿠지 판 없음
                .count(null)   // 포인트 충전이므로 뽑기 횟수 없음
                .amount(request.getAmount())
                .orderId(orderId)
                .status(SessionStatus.PENDING)
                .sessionType(SessionType.POINT_CHARGE)
                .metadata(String.format("{\"type\":\"POINT_CHARGE\",\"bonusPoints\":%d}", bonusPoints))
                .expiresAt(LocalDateTime.now().plusMinutes(30))
                .build();

        paymentSessionRepository.save(session);

        businessLogger.info("[PAYMENT_PREPARE] type=POINT_CHARGE, memberId={}, orderId={}, amount={}, bonusPoints={}",
                memberId, orderId, request.getAmount(), bonusPoints);

        return new ChargePrepareResponse(orderId, request.getAmount(), bonusPoints);
    }

    /**
     * 포인트 충전 승인 (포트원 결제 확인 + 포인트 지급)
     * - 포트원에서 결제를 조회·검증하고, 성공 시 회원의 포인트를 증가시킵니다.
     */
    public ChargeConfirmResponse confirmCharge(Long memberId, ChargeConfirmRequest request) {
        // 승인 의도는 업무 트랜잭션이 잠금을 잡기 전에 독립적으로 커밋합니다.
        paymentRecoveryService.registerAttempt(memberId, request.getPaymentKey(), request.getOrderId(),
                request.getAmount(), SessionType.POINT_CHARGE, null, null);
        paymentRecoveryService.compensateOnRollback(request.getOrderId());
        // 포인트 변경은 회원, 결제 세션 순서로 잠가 중복 승인과 잔액 갱신 충돌을 막습니다.
        Member member = memberRepository.findByIdWithLock(memberId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 회원입니다."));

        // 1. 세션 검증
        PaymentSession session = paymentSessionRepository.findByOrderIdWithLock(request.getOrderId())
                .orElseThrow(() -> new IllegalArgumentException("유효하지 않은 결제 세션입니다."));

        if (!session.getMember().getId().equals(memberId)) {
            throw new IllegalArgumentException("결제 세션의 소유자가 아닙니다.");
        }

        com.fasterxml.jackson.databind.JsonNode completed = paymentRecoveryService.completedResult(session,
                request.getPaymentKey(), request.getAmount());
        if (completed != null) {
            return new ChargeConfirmResponse(completed.path("pointsCharged").intValue(),
                    completed.path("bonusPoints").intValue(), completed.path("totalPoints").intValue());
        }

        if (session.getStatus() != SessionStatus.PENDING) {
            throw new IllegalArgumentException("이미 처리된 결제 세션입니다.");
        }

        if (session.getExpiresAt().isBefore(LocalDateTime.now())) {
            session.updateStatus(SessionStatus.EXPIRED);
            throw new IllegalArgumentException("결제 세션이 만료되었습니다. 다시 시도해주세요.");
        }

        if (!session.getAmount().equals(request.getAmount())) {
            throw new IllegalArgumentException("결제 요청 금액이 세션과 일치하지 않습니다.");
        }

        if (session.getSessionType() != SessionType.POINT_CHARGE) {
            throw new IllegalArgumentException("포인트 충전 세션이 아닙니다.");
        }

        // 2. 포트원 결제 확인
        try {
            paymentRecoveryService.confirm(session, request.getPaymentKey(), request.getAmount());
        } catch (Exception e) {
            businessLogger.error("[PAYMENT_FAIL] type=POINT_CHARGE, memberId={}, orderId={}, reason=\"{}\"", memberId, request.getOrderId(), e.getMessage());
            throw e; // 재발생시켜서 글로벌 에러 헨들러로 넘김
        }

        // 4. 결제 영수증 저장
        Payment payment = Payment.builder()
                .member(member)
                .pguid(request.getPaymentKey())
                .merchantUid(request.getOrderId())
                .amount(BigDecimal.valueOf(request.getAmount()))
                .paymentMethod("PORTONE")
                .status(PaymentStatus.PAID)
                .paidAt(OffsetDateTime.now())
                .build();
        Payment savedPayment = paymentRepository.save(payment);

        // 5. 회원 포인트 증가 (1원 = 1포인트)
        member.addPoint(request.getAmount());

        // 6. 충전 포인트 내역 기록
        PointHistory chargeHistory = PointHistory.builder()
                .member(member)
                .payment(savedPayment)
                .amount(request.getAmount())
                .type(PointType.CHARGE)
                .description(String.format("포인트 충전 (%,d원)", request.getAmount()))
                .appliedRewardRate(0)
                .build();
        pointHistoryRepository.save(chargeHistory);

        // 7. 보너스 포인트 계산 및 적립
        int bonusPoints = calculateBonusPoints(request.getAmount());
        if (bonusPoints > 0) {
            member.addPoint(bonusPoints);
            PointHistory bonusHistory = PointHistory.builder()
                    .member(member)
                    .payment(savedPayment)
                    .amount(bonusPoints)
                    .type(PointType.REWARD)
                    .description(String.format("충전 보너스 포인트 지급 (%,d원 충전)", request.getAmount()))
                    .appliedRewardRate(0)
                    .build();
            pointHistoryRepository.save(bonusHistory);
            businessLogger.info("[POINT_REWARD] type=CHARGE_BONUS, memberId={}, bonusPoints={}", memberId, bonusPoints);
        }

        businessLogger.info("[PAYMENT_SUCCESS] type=POINT_CHARGE, memberId={}, orderId={}, amount={}, bonus={}, newBalance={}",
                memberId, request.getOrderId(), request.getAmount(), bonusPoints, member.getPoint());

        ChargeConfirmResponse response = new ChargeConfirmResponse(request.getAmount(), bonusPoints, member.getPoint());
        paymentRecoveryService.complete(session, response);
        return response;
    }

    /**
     * 포인트 사용/충전 내역 조회
     * - 최신순으로 반환합니다.
     */
    @Transactional(readOnly = true)
    public List<PointHistoryResponse> getPointHistory(Long memberId) {
        return pointHistoryRepository.findAllByMemberIdOrderByCreatedAtDesc(memberId)
                .stream()
                .map(PointHistoryResponse::new)
                .collect(Collectors.toList());
    }

    /**
     * 충전 금액 구간별 보너스 포인트 계산 (서버 권위)
     * 프론트 PRESET_AMOUNTS 와 동일한 기준 적용:
     *   30,000원 이상  →  500P
     *   50,000원 이상  → 1,500P
     *  100,000원 이상  → 5,000P
     */
    private int calculateBonusPoints(int amount) {
        if (amount >= 100_000) return 5_000;
        if (amount >= 50_000)  return 1_500;
        if (amount >= 30_000)  return 500;
        return 0;
    }
}
