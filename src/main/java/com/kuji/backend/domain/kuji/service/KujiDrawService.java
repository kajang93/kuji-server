package com.kuji.backend.domain.kuji.service;

import com.kuji.backend.domain.kuji.dto.DrawHistoryResponse;
import com.kuji.backend.domain.kuji.dto.KujiDrawRequest;
import com.kuji.backend.domain.kuji.dto.KujiDrawResponse;
import com.kuji.backend.domain.kuji.dto.KujiItemResponse;
import com.kuji.backend.domain.kuji.dto.PreparePaymentRequest;
import com.kuji.backend.domain.kuji.dto.PreparePaymentResponse;
import com.kuji.backend.domain.kuji.dto.RecentDrawResponse;
import com.kuji.backend.domain.kuji.dto.UnopenedDrawResponse;
import com.kuji.backend.domain.kuji.entity.KujiBoard;
import com.kuji.backend.domain.kuji.entity.KujiItem;
import com.kuji.backend.domain.kuji.entity.DrawHistory;
import com.kuji.backend.domain.kuji.enums.BoardStatus;
import com.kuji.backend.domain.kuji.enums.DrawStatus;
import com.kuji.backend.domain.kuji.repository.KujiBoardRepository;
import com.kuji.backend.domain.kuji.repository.KujiItemRepository;
import com.kuji.backend.domain.kuji.repository.DrawHistoryRepository;
import com.kuji.backend.domain.member.entity.Member;
import com.kuji.backend.domain.member.entity.PointHistory;
import com.kuji.backend.domain.member.enums.PointType;
import com.kuji.backend.domain.payment.entity.Payment;
import com.kuji.backend.domain.payment.entity.PaymentSession;
import com.kuji.backend.domain.payment.enums.PaymentStatus;
import com.kuji.backend.domain.payment.enums.PaymentType;
import com.kuji.backend.domain.payment.enums.SessionStatus;
import com.kuji.backend.domain.payment.enums.SessionType;
import com.kuji.backend.domain.payment.repository.PaymentRepository;
import com.kuji.backend.domain.payment.repository.PaymentSessionRepository;
import com.kuji.backend.domain.payment.service.PaymentRecoveryService;
import com.kuji.backend.domain.settlement.service.SettlementService;
import com.kuji.backend.domain.member.repository.MemberRepository;
import com.kuji.backend.domain.member.repository.PointHistoryRepository;
import com.kuji.backend.domain.notification.service.WishlistNotificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
@RequiredArgsConstructor
public class KujiDrawService {

    private static final Logger businessLogger = LoggerFactory.getLogger("BUSINESS_LOGGER");

    private final KujiBoardRepository kujiBoardRepository;
    private final KujiItemRepository kujiItemRepository;
    private final DrawHistoryRepository drawHistoryRepository;
    private final MemberRepository memberRepository;
    private final PointHistoryRepository pointHistoryRepository;
    private final KujiItemService kujiItemService;
    private final WishlistNotificationService wishlistNotificationService;
    private final PaymentRecoveryService paymentRecoveryService;
    private final SettlementService settlementService;
    private final PaymentRepository paymentRepository;
    private final PaymentSessionRepository paymentSessionRepository;
    private final org.springframework.messaging.simp.SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    private final KujiDrawPicker kujiDrawPicker;
    private final KujiDrawAvailability kujiDrawAvailability;

    private void validateSaleAvailable(KujiBoard board) {
        KujiDrawAvailability.validateSaleAvailable(board);
    }

    private int calculateRequiredAmount(KujiBoard board, int count) {
        return KujiDrawAvailability.calculateRequiredAmount(board, count);
    }

    /**
     * PG 결제 준비 (세션 생성)
     */
    @Transactional
    public PreparePaymentResponse preparePayment(Long memberId, Long boardId, PreparePaymentRequest request) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new IllegalArgumentException("회원을 찾을 수 없습니다."));
        
        KujiBoard board = kujiBoardRepository.findById(boardId)
                .orElseThrow(() -> new IllegalArgumentException("쿠지 판을 찾을 수 없습니다."));
                
        int count = (request.getCount() != null) ? request.getCount() : 1;
        int pointsUsed = (request.getPointsUsed() != null) ? request.getPointsUsed() : 0;
        
        if (pointsUsed > 0 && member.getPoint() < pointsUsed) {
            throw new IllegalArgumentException("포인트가 부족합니다.");
        }
        
        validateSaleAvailable(board);
        int totalOriginalAmount = calculateRequiredAmount(board, count);
        List<KujiItem> items = kujiItemRepository.findAllByKujiBoardIdOrderByGradeAsc(boardId);
        LastPrizeRules.validateLastPrize(items);
        if (LastPrizeRules.remainingTickets(items) < count) {
            throw new IllegalStateException("요청한 수량보다 남은 일반 티켓이 부족합니다.");
        }
        if (pointsUsed < 0) {
            throw new IllegalArgumentException("사용 포인트는 음수일 수 없습니다.");
        }
        if (pointsUsed > totalOriginalAmount) {
            pointsUsed = totalOriginalAmount;
        }
        
        int amount = totalOriginalAmount - pointsUsed;
        // 한국결제네트웍스 결제창은 주문번호를 영문·숫자 32자 이하로만 받는다.
        String orderId = "KUJI" + UUID.randomUUID().toString().replace("-", "").substring(0, 28);
        
        String metadata = String.format(
                "{\"type\":\"KUJI_DRAW\",\"boardId\":%d,\"count\":%d,\"pointsUsed\":%d}",
                boardId, count, pointsUsed);

        PaymentSession session = PaymentSession.builder()
                .member(member)
                .board(board)
                .count(count)
                .amount(amount)
                .orderId(orderId)
                .status(SessionStatus.PENDING)
                .sessionType(SessionType.KUJI_DRAW)
                .metadata(metadata)
                .expiresAt(LocalDateTime.now().plusMinutes(30))
                .build();
                
        paymentSessionRepository.save(session);
        
        return new PreparePaymentResponse(orderId, amount, board.getTitle());
    }

    /**
     * 무작위 뽑기 실행 (결제 연동 및 비관적 락 적용)
     */
    @Transactional
    public KujiDrawResponse draw(Long memberId, Long boardId, KujiDrawRequest request) {
        int count = (request.getCount() != null) ? request.getCount() : 1;
        if (request.getPaymentType() == PaymentType.PG) {
            paymentRecoveryService.registerAttempt(memberId, request.getPaymentKey(), request.getOrderId(),
                    request.getAmount(), SessionType.KUJI_DRAW, boardId, count);
            paymentRecoveryService.compensateOnRollback(request.getOrderId());
        }

        // 충전과 같은 순서로 회원을 먼저 잠가 포인트 차감과 적립을 직렬화합니다.
        Member member = memberRepository.findByIdWithLock(memberId)
                .orElseThrow(() -> new IllegalArgumentException("회원을 찾을 수 없습니다."));

        // 구매 묶음 키: PG는 주문번호, 포인트는 클라이언트 요청 ID (구버전 앱은 요청마다 새 키)
        String requestKey = resolveRequestKey(request);
        if (request.getPaymentType() == PaymentType.POINT) {
            // 회원을 잠근 뒤 확인하므로 같은 요청이 동시에 와도 두 번 결제되지 않습니다.
            List<DrawHistory> previous = drawHistoryRepository.findAllByMemberIdAndRequestKey(memberId, requestKey);
            if (!previous.isEmpty()) {
                if (!previous.get(0).getKujiBoard().getId().equals(boardId)) {
                    throw new IllegalArgumentException("이미 처리된 구매 요청입니다. 화면을 새로고침한 뒤 다시 시도해 주세요.");
                }
                businessLogger.info("[DRAW_REPLAY] memberId={}, boardId={}, requestKey={}", memberId, boardId, requestKey);
                return replayResponse(previous, boardId, requestKey);
            }
        }

        // 회원, 결제 세션, 쿠지 판 순서로 잠가 중복 승인과 재고 경합을 막습니다.
        PaymentSession session = null;
        if (request.getPaymentType() == PaymentType.PG) {
            if (request.getOrderId() == null) {
                throw new IllegalArgumentException("주문 번호(orderId)가 필요합니다.");
            }
            session = paymentSessionRepository.findByOrderIdWithLock(request.getOrderId())
                    .orElseThrow(() -> new IllegalArgumentException("유효하지 않은 결제 세션입니다."));
            if (!session.getMember().getId().equals(memberId) || session.getSessionType() != SessionType.KUJI_DRAW
                    || session.getBoard() == null || !session.getBoard().getId().equals(boardId)
                    || !Integer.valueOf(count).equals(session.getCount()) || !session.getAmount().equals(request.getAmount())) {
                throw new IllegalArgumentException("결제 요청이 준비된 주문과 일치하지 않습니다.");
            }
            // 완료 주문은 판매 종료나 재고 소진과 무관하게 원래 추첨 결과를 재사용합니다.
            com.fasterxml.jackson.databind.JsonNode completed = paymentRecoveryService.completedResult(session,
                    request.getPaymentKey(), request.getAmount());
            if (completed != null) {
                List<KujiItemResponse> results = objectMapper.convertValue(completed.path("results"),
                        new com.fasterxml.jackson.core.type.TypeReference<List<KujiItemResponse>>() {});
                return KujiDrawResponse.builder().results(results)
                        .totalRemaining(completed.path("totalRemaining").intValue()).requestKey(requestKey).build();
            }
        }

        KujiBoard board;
        List<KujiItem> allItems;
        int totalRequiredAmount;
        Payment savedPayment = null;
        int usedPoints = 0;

        if (request.getPaymentType() == PaymentType.POINT) {
            // 포인트 결제는 외부 호출이 없으므로 쿠지 판을 먼저 잠그고 바로 차감합니다.
            board = kujiBoardRepository.findByIdWithLock(boardId)
                    .orElseThrow(() -> new IllegalArgumentException("쿠지 판을 찾을 수 없습니다."));
            validateSaleAvailable(board);
            totalRequiredAmount = calculateRequiredAmount(board, count);
            allItems = kujiItemRepository.findAllByKujiBoardIdOrderByGradeAsc(boardId);
            KujiDrawAvailability.validateStock(allItems, count);
            usedPoints = totalRequiredAmount;
            member.deductPoint(totalRequiredAmount);
        } else if (request.getPaymentType() == PaymentType.PG) {
            // 포트원 결제 확인(최대 수 초)을 기다리는 동안 쿠지 판 락을 잡지 않도록,
            // 락 없는 사전 확인 → 승인 → 판 잠금 후 재검증 순서로 진행합니다.
            // 승인 뒤 재검증에 실패하면 예외로 롤백되고, PaymentRecoveryService 가 등록한
            // 롤백 훅(PaymentCompensationService)이 승인된 결제를 자동 취소합니다.
            try {
                totalRequiredAmount = kujiDrawAvailability.precheck(boardId, count);
            } catch (IllegalStateException e) {
                // 포트원 결제는 이미 끝났으므로 처리하지 못하면 결제 금액을 돌려준다는 것을 함께 알린다.
                throw new IllegalStateException(e.getMessage() + " 결제된 금액은 자동으로 취소됩니다.", e);
            }
            // PG 결제: 잠근 결제 세션이 현재 구매 요청과 일치하는지 확인합니다.
            if (!session.getMember().getId().equals(memberId)
                    || session.getSessionType() != SessionType.KUJI_DRAW
                    || session.getBoard() == null || !session.getBoard().getId().equals(boardId)
                    || !Integer.valueOf(count).equals(session.getCount())) {
                throw new IllegalArgumentException("결제 세션의 구매자, 쿠지 판 또는 수량이 요청과 일치하지 않습니다.");
            }
            if (session.getStatus() != SessionStatus.PENDING) {
                throw new IllegalArgumentException("이미 처리되었거나 유효하지 않은 결제 세션입니다.");
            }
            
            if (session.getExpiresAt().isBefore(LocalDateTime.now())) {
                session.updateStatus(SessionStatus.FAILED);
                throw new IllegalArgumentException("결제 유효 시간이 만료되었습니다.");
            }
            
            if (request.getAmount() == null || !request.getAmount().equals(session.getAmount())) {
                throw new IllegalArgumentException("결제 요청 금액이 세션과 일치하지 않습니다.");
            }
            
            try {
                usedPoints = session.getMetadata() == null ? 0
                        : objectMapper.readTree(session.getMetadata()).path("pointsUsed").asInt(0);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalArgumentException("결제 세션의 포인트 정보를 확인하지 못했습니다.");
            }
            if (usedPoints < 0 || usedPoints > totalRequiredAmount
                    || session.getAmount() != totalRequiredAmount - usedPoints) {
                throw new IllegalArgumentException("결제 세션의 총 결제 금액이 일치하지 않습니다.");
            }
            if (usedPoints > member.getPoint()) {
                throw new IllegalArgumentException("포인트가 부족합니다.");
            }

            // 포트원 결제 확인 (실패 시 예외 발생 및 롤백)
            try {
                paymentRecoveryService.confirm(session, request.getPaymentKey(), request.getAmount());
            } catch (Exception e) {
                businessLogger.error("[PAYMENT_FAIL] type=KUJI_DRAW, memberId={}, orderId={}, reason=\"{}\"", memberId, request.getOrderId(), e.getMessage());
                throw e;
            }
            
            if (usedPoints > 0) {
                member.deductPoint(usedPoints);
            }
            
            // 결제 성공 시 결제(영수증) 내역 저장
            Payment payment = Payment.builder()
                    .member(member)
                    .pguid(request.getPaymentKey())
                    .merchantUid(request.getOrderId())
                    .amount(BigDecimal.valueOf(request.getAmount()))
                    .paymentMethod("PORTONE")
                    .status(PaymentStatus.PAID)
                    .paidAt(OffsetDateTime.now())
                    .build();
            savedPayment = paymentRepository.save(payment);
            businessLogger.info("[PAYMENT_SUCCESS] type=KUJI_DRAW, memberId={}, orderId={}, amount={}",
                    memberId, request.getOrderId(), request.getAmount());

            // 승인 완료 후에야 쿠지 판을 잠그고, 그 사이 매진·판매중지·가격 변경이 없었는지 다시 확인합니다.
            board = kujiBoardRepository.findByIdWithLock(boardId)
                    .orElseThrow(() -> new IllegalArgumentException("쿠지 판을 찾을 수 없습니다."));
            allItems = kujiItemRepository.findAllByKujiBoardIdOrderByGradeAsc(boardId);
            try {
                validateSaleAvailable(board);
                if (calculateRequiredAmount(board, count) != totalRequiredAmount) {
                    throw new IllegalStateException("결제 중 상품 가격이 변경되었습니다.");
                }
                KujiDrawAvailability.validateStock(allItems, count);
            } catch (RuntimeException e) {
                businessLogger.warn("[PAYMENT_AUTO_CANCEL] type=KUJI_DRAW, memberId={}, orderId={}, reason=\"{}\"",
                        memberId, request.getOrderId(), e.getMessage());
                throw new IllegalStateException(e.getMessage() + " 결제된 금액은 자동으로 취소됩니다.", e);
            }
        } else {
            throw new IllegalArgumentException("지원하지 않는 결제 방식입니다.");
        }

        // 2. 잠근 쿠지 판과 상품 목록으로 추첨합니다 (SecureRandom + 감사 로그).
        // 라스트상은 일반 티켓에 포함하지 않고 마지막 일반 티켓 구매자에게만 추가합니다.
        String drawId = requestKey;
        List<KujiItem> winningItems = kujiDrawPicker.pick(allItems, count, drawId, memberId, boardId);
        List<DrawHistory> drawHistories = new ArrayList<>();

        for (KujiItem item : winningItems) {
            DrawHistory history = DrawHistory.builder().status(DrawStatus.DRAWN).member(member)
                    .kujiBoard(board).kujiItem(item).requestKey(requestKey).build();
            drawHistories.add(drawHistoryRepository.save(history));
            businessLogger.info("[DRAW_SUCCESS] memberId={}, boardId={}, grade={}, itemName={}",
                    memberId, boardId, item.getGrade(), item.getName());

            String grade = item.getGrade().toUpperCase(java.util.Locale.ROOT);
            if (grade.startsWith("A") || grade.startsWith("B") || grade.startsWith("C") || LastPrizeRules.isLastGrade(grade)) {
                RecentDrawResponse tickerDto = RecentDrawResponse.builder()
                        .maskedNickname(maskNickname(member.getNickname())).boardTitle(board.getTitle())
                        .grade(item.getGrade()).itemName(item.getName()).createdAt(LocalDateTime.now()).build();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() {
                        try { messagingTemplate.convertAndSend("/topic/draw-ticker", tickerDto); }
                        catch (RuntimeException e) { businessLogger.warn("당첨 티커 전송 실패. boardId={}", boardId); }
                    }
                });
            }
        }

        DrawHistory firstHistory = drawHistories.isEmpty() ? null : drawHistories.get(0);

        // 3-1. 포인트 결제인 경우 '사용' 내역 기록
        if (usedPoints > 0 && firstHistory != null) {
            PointHistory useHistory = PointHistory.builder()
                    .member(member)
                    .drawHistory(firstHistory) // NOT NULL 우회를 위해 첫 번째 추첨내역 연결
                    .amount(usedPoints)
                    .type(PointType.USE)
                    .description(String.format("[%s] %d회 뽑기 포인트 결제", board.getTitle(), count))
                    .appliedRewardRate(0)
                    .build();
            pointHistoryRepository.save(useHistory);
        }

        // 4. 포인트 적립: rewardRate 는 1장당 고정 포인트. 포인트로 낸 금액에는 적립하지 않고,
        //    카드(PG)로 실제 결제한 비율만큼만 적립한다. (전액 포인트 결제 → 0P)
        if (board.getRewardRate() != null && board.getRewardRate() > 0 && totalRequiredAmount > 0) {
            long paidAmount = Math.max(0, totalRequiredAmount - usedPoints);
            int rewardAmount = (int) ((long) count * board.getRewardRate() * paidAmount / totalRequiredAmount);
            if (rewardAmount > 0) {
                member.addPoint(rewardAmount);

                PointHistory pointHistory = PointHistory.builder()
                        .member(member)
                        .drawHistory(firstHistory)
                        .payment(savedPayment) // PG 결제였다면 payment 객체 연결
                        .amount(rewardAmount)
                        .type(PointType.REWARD)
                        .description(
                                usedPoints > 0
                                        ? String.format("[%s] %d장 뽑기 적립 (1장당 %dP, 포인트 사용분 제외)", board.getTitle(), count, board.getRewardRate())
                                        : String.format("[%s] %d장 뽑기 적립 (1장당 %dP)", board.getTitle(), count, board.getRewardRate()))
                        .appliedRewardRate(board.getRewardRate())
                        .build();
                pointHistoryRepository.save(pointHistory);
            }
        }

        settlementService.recordSale(member, board, savedPayment, count, totalRequiredAmount, usedPoints, drawHistories);

        // 5. 결과 반환
        List<KujiItemResponse> resultDtos = toResultDtos(drawHistories);

        int finalTotalRemain = Math.toIntExact(LastPrizeRules.remainingTickets(allItems));

        // 7. 마감임박 알림 발송 트리거 (잔여 수량이 5개 이하로 떨어졌을 때, 그리고 당첨 전에는 5개 초과였을 때 딱 한 번만 발송)
        int initialTotalRemain = finalTotalRemain + count;
        if (initialTotalRemain > 5 && finalTotalRemain <= 5 && finalTotalRemain > 0) {
            wishlistNotificationService.notifyClosingSoon(board, finalTotalRemain);
        }

        KujiDrawResponse response = KujiDrawResponse.builder()
                .results(resultDtos)
                .totalRemaining(finalTotalRemain)
                .requestKey(requestKey)
                .build();
        if (session != null) paymentRecoveryService.complete(session, response);
        return response;
    }

    private static final java.util.regex.Pattern REQUEST_ID_PATTERN = java.util.regex.Pattern.compile("^[A-Za-z0-9-]{8,64}$");

    private String resolveRequestKey(KujiDrawRequest request) {
        if (request.getPaymentType() == PaymentType.PG) return request.getOrderId();
        String requestId = request.getRequestId();
        if (requestId == null || requestId.isBlank()) return "POINT-" + UUID.randomUUID(); // 구버전 앱 호환
        if (!REQUEST_ID_PATTERN.matcher(requestId).matches()) {
            throw new IllegalArgumentException("구매 요청 정보가 올바르지 않습니다. 화면을 새로고침한 뒤 다시 시도해 주세요.");
        }
        return "POINT-" + requestId;
    }

    private KujiDrawResponse replayResponse(List<DrawHistory> histories, Long boardId, String requestKey) {
        List<KujiItemResponse> results = toResultDtos(histories);
        int remaining = Math.toIntExact(LastPrizeRules.remainingTickets(
                kujiItemRepository.findAllByKujiBoardIdOrderByGradeAsc(boardId)));
        return KujiDrawResponse.builder().results(results).totalRemaining(remaining).requestKey(requestKey).build();
    }

    private List<KujiItemResponse> toResultDtos(List<DrawHistory> histories) {
        List<KujiItemResponse> results = new ArrayList<>();
        for (DrawHistory history : histories) {
            KujiItemResponse dto = kujiItemService.convertToResponse(history.getKujiItem());
            dto.setDrawHistoryId(history.getId());
            results.add(dto);
        }
        return results;
    }

    /**
     * 결제·추첨은 끝났지만 아직 개봉하지 않은 구매 목록 (오래된 순, 구매 단위로 묶음)
     */
    @Transactional(readOnly = true)
    public List<UnopenedDrawResponse> getUnopenedDraws(Long memberId) {
        java.util.Map<String, List<DrawHistory>> groups = new java.util.LinkedHashMap<>();
        for (DrawHistory history : drawHistoryRepository.findUnopened(memberId, DrawStatus.DRAWN)) {
            groups.computeIfAbsent(history.getRequestKey(), key -> new ArrayList<>()).add(history);
        }
        return groups.entrySet().stream().map(entry -> UnopenedDrawResponse.builder()
                .requestKey(entry.getKey())
                .boardId(entry.getValue().get(0).getKujiBoard().getId())
                .boardTitle(entry.getValue().get(0).getKujiBoard().getTitle())
                .results(toResultDtos(entry.getValue()))
                .build()).toList();
    }

    /**
     * 개봉 연출을 끝낸 구매를 개봉 완료로 기록 (본인 구매만, 여러 번 호출해도 안전)
     */
    @Transactional
    public void markDrawsOpened(Long memberId, String requestKey) {
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 80) {
            throw new IllegalArgumentException("개봉할 구매 정보가 올바르지 않습니다.");
        }
        drawHistoryRepository.markOpened(memberId, requestKey, LocalDateTime.now());
    }

    /**
     * 내 당첨 내역(보관함) 조회
     */
    @Transactional(readOnly = true)
    public List<DrawHistoryResponse> getMyDrawHistory(Long memberId) {
        // fetch join으로 board/item/이미지/배송/판매자 정보를 한 번에 로딩 (행당 5~6쿼리 N+1 제거)
        List<DrawHistory> histories = drawHistoryRepository.findAllByMemberIdWithDetails(memberId);

        return histories.stream()
                .map(h -> DrawHistoryResponse.builder()
                        .id(h.getId())
                        .boardTitle(h.getKujiBoard().getTitle())
                        .grade(h.getKujiItem().getGrade())
                        .itemName(h.getKujiItem().getName())
                        .itemImageUrl(h.getKujiItem().getKujiItemImages().isEmpty() ? ""
                                : h.getKujiItem().getKujiItemImages().get(0).getImageUrl())
                        .status(h.getStatus())
                        .createdAt(h.getCreatedAt())
                        .shippingId(h.getShipping() != null ? h.getShipping().getId() : null)
                        .price(h.getKujiBoard().getPricePerDraw())
                        .sellerName(h.getKujiBoard().getMember().getBusinessInfo() != null
                                ? h.getKujiBoard().getMember().getBusinessInfo().getCompanyName()
                                : h.getKujiBoard().getMember().getNickname())
                        .build())
                .toList();
    }

    /**
     * 전역 최근 당첨 내역 조회 (티커용)
     */
    @Transactional(readOnly = true)
    public List<RecentDrawResponse> getRecentDrawHistory() {
        // 최신 20건 중 A, B, C, Last 상만 조회 (티커는 하위 상을 노출하지 않음)
        List<DrawHistory> histories = drawHistoryRepository.findRecentHighGradeDraws(org.springframework.data.domain.PageRequest.of(0, 20));

        return histories.stream()
                .map(h -> RecentDrawResponse.builder()
                        .maskedNickname(maskNickname(h.getMember().getNickname()))
                        .boardTitle(h.getKujiBoard().getTitle())
                        .grade(h.getKujiItem().getGrade())
                        .itemName(h.getKujiItem().getName())
                        .createdAt(h.getCreatedAt())
                        .build())
                .toList();
    }

    /**
     * 닉네임 마스킹 (예: 홍길동 -> 홍** / ka**** -> ka***)
     */
    private String maskNickname(String nickname) {
        if (nickname == null || nickname.length() < 2) return "*";
        return nickname.substring(0, 2) + "*".repeat(Math.max(1, nickname.length() - 2));
    }
}
