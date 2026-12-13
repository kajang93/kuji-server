package com.kuji.backend.domain.kuji.entity;

import com.kuji.backend.domain.kuji.enums.DrawStatus;
import com.kuji.backend.domain.member.entity.Member;
import com.kuji.backend.domain.shipping.entity.Shipping;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Entity
@Table(name = "drawhistory", indexes = {
        @Index(name = "idx_drawhistory_member_created", columnList = "member_id, created_at"),
        @Index(name = "idx_drawhistory_board", columnList = "kuji_board_id"),
        @Index(name = "idx_drawhistory_created", columnList = "created_at"),
        @Index(name = "idx_drawhistory_member_request", columnList = "member_id, request_key")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@EntityListeners(AuditingEntityListener.class)
public class DrawHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    // PostgreSQL의 커스텀 Enum(draw_status)과 매핑
    @Column(nullable = false)
    private DrawStatus status;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "kuji_board_id", nullable = false)
    private KujiBoard kujiBoard;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "kuji_item_id", nullable = false)
    private KujiItem kujiItem;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "delivery_id")
    private Shipping shipping;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    // 같은 구매 요청(포인트 요청 ID 또는 PG 주문번호)으로 만든 추첨을 묶는 키.
    // 같은 키로 다시 요청하면 새로 결제하지 않고 기존 결과를 돌려준다.
    @Column(name = "request_key", length = 80)
    private String requestKey;

    // 사용자가 개봉 연출을 끝낸 시각. null이면 미개봉이라 앱 진입 시 개봉 화면으로 복원한다.
    @Column(name = "opened_at")
    private LocalDateTime openedAt;

    @Builder
    public DrawHistory(DrawStatus status, Member member, KujiBoard kujiBoard, KujiItem kujiItem, String requestKey) {
        this.status = (status != null) ? status : DrawStatus.DRAWN;
        this.member = member;
        this.kujiBoard = kujiBoard;
        this.kujiItem = kujiItem;
        this.requestKey = requestKey;
    }

    public void setShipping(Shipping shipping) {
        this.shipping = shipping;
        this.status = DrawStatus.SHIPPING_REQUESTED; // 배송 요청 상태로 변경
    }

    public void startShipping() {
        this.status = DrawStatus.SHIPPING;
    }

    public void completeDelivery() {
        this.status = DrawStatus.DELIVERED;
    }
}
