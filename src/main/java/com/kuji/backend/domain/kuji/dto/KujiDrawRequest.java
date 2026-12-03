package com.kuji.backend.domain.kuji.dto;

import com.kuji.backend.domain.payment.enums.PaymentType;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class KujiDrawRequest {
    private Integer count;
    private PaymentType paymentType;

    // 포인트 결제 중복 방지용 요청 ID (클라이언트가 구매 시도마다 생성, 재시도 시 같은 값 재사용)
    private String requestId;
    
    // PG 결제 시에만 넘어오는 필드
    private String paymentKey;
    private String orderId;
    private Integer amount;
}
