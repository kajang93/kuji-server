package com.kuji.backend.domain.kuji.repository;

import com.kuji.backend.domain.kuji.entity.DrawHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

import com.kuji.backend.domain.shipping.entity.Shipping;

@Repository
public interface DrawHistoryRepository extends JpaRepository<DrawHistory, Long> {
    boolean existsByKujiBoardId(Long boardId);
    List<DrawHistory> findAllByMemberIdOrderByCreatedAtDesc(Long memberId);
    List<DrawHistory> findAllByShipping(Shipping shipping); // 배송 꾸러미별 상품 조회용 추가
    List<DrawHistory> findTop20ByOrderByCreatedAtDesc(); // 티커용 최신 20건 조회 (기존)

    // 같은 구매 요청으로 이미 만든 추첨이 있으면 재결제 없이 그대로 돌려주기 위한 조회
    @org.springframework.data.jpa.repository.Query("SELECT d FROM DrawHistory d JOIN FETCH d.kujiItem JOIN FETCH d.kujiBoard "
            + "WHERE d.member.id = :memberId AND d.requestKey = :requestKey ORDER BY d.id ASC")
    List<DrawHistory> findAllByMemberIdAndRequestKey(@org.springframework.data.repository.query.Param("memberId") Long memberId,
            @org.springframework.data.repository.query.Param("requestKey") String requestKey);

    // 결제는 끝났지만 개봉하지 않은 추첨 (요청키가 있는 새 구매만 대상, 배송 등으로 진행된 건 제외)
    @org.springframework.data.jpa.repository.Query("SELECT d FROM DrawHistory d JOIN FETCH d.kujiItem JOIN FETCH d.kujiBoard "
            + "WHERE d.member.id = :memberId AND d.requestKey IS NOT NULL AND d.openedAt IS NULL AND d.status = :status ORDER BY d.id ASC")
    List<DrawHistory> findUnopened(@org.springframework.data.repository.query.Param("memberId") Long memberId,
            @org.springframework.data.repository.query.Param("status") com.kuji.backend.domain.kuji.enums.DrawStatus status);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("UPDATE DrawHistory d SET d.openedAt = :now "
            + "WHERE d.member.id = :memberId AND d.requestKey = :requestKey AND d.openedAt IS NULL")
    int markOpened(@org.springframework.data.repository.query.Param("memberId") Long memberId,
            @org.springframework.data.repository.query.Param("requestKey") String requestKey,
            @org.springframework.data.repository.query.Param("now") java.time.LocalDateTime now);

    // 내 당첨 내역 조회 (연관 엔티티 fetch join으로 N+1 제거)
    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT d FROM DrawHistory d " +
            "JOIN FETCH d.kujiBoard b " +
            "JOIN FETCH b.member bm " +
            "LEFT JOIN FETCH bm.businessInfo " +
            "JOIN FETCH d.kujiItem i " +
            "LEFT JOIN FETCH i.kujiItemImages " +
            "LEFT JOIN FETCH d.shipping " +
            "WHERE d.member.id = :memberId ORDER BY d.createdAt DESC")
    List<DrawHistory> findAllByMemberIdWithDetails(@org.springframework.data.repository.query.Param("memberId") Long memberId);

    // 티커용 상위 등상(A, B, C, Last) 최신 내역 조회 (fetch join으로 N+1 제거)
    @org.springframework.data.jpa.repository.Query("SELECT d FROM DrawHistory d " +
            "JOIN FETCH d.member JOIN FETCH d.kujiBoard b JOIN FETCH d.kujiItem i " +
            "WHERE b.status IN (com.kuji.backend.domain.kuji.enums.BoardStatus.ACTIVE, com.kuji.backend.domain.kuji.enums.BoardStatus.FINISHED) " +
            "AND b.previewOnly = false " +
            "AND (i.grade LIKE 'A%' OR i.grade LIKE 'B%' OR i.grade LIKE 'C%' OR UPPER(i.grade) LIKE '%LAST%') ORDER BY d.createdAt DESC")
    List<DrawHistory> findRecentHighGradeDraws(org.springframework.data.domain.Pageable pageable);

    // [Seller] 사업자의 쿠지판에서 발생한 배송 대기 등 특정 상태의 내역 건수 조회
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(d) FROM DrawHistory d WHERE d.kujiBoard.member.id = :sellerId AND d.status = :status")
    Long countByKujiBoardMemberIdAndStatus(@org.springframework.data.repository.query.Param("sellerId") Long sellerId, @org.springframework.data.repository.query.Param("status") com.kuji.backend.domain.kuji.enums.DrawStatus status);
    // 운영 리포트의 뽑기 내역은 결제 건수와 구분해 하루 단위로 집계합니다.
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(d) FROM DrawHistory d WHERE d.createdAt >= :startDate AND d.createdAt < :endDate")
    Long countDrawsCreatedBetween(@org.springframework.data.repository.query.Param("startDate") java.time.LocalDateTime startDate,
                                 @org.springframework.data.repository.query.Param("endDate") java.time.LocalDateTime endDate);
}
