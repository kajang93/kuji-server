package com.kuji.backend.domain.member.dto;

import com.kuji.backend.domain.member.entity.Member;
import com.kuji.backend.domain.member.enums.RoleType;

import java.time.LocalDate;

/**
 * 회원 프로필 정보 응답 DTO (Record 사용)
 */
public record MemberProfileResponse(
        Long memberId,
        String email,
        String nickname,
        String profileImageUrl,
        String phoneNumber,
        LocalDate birthDate,
        String address,
        String addressDetail,
        Integer points,
        RoleType role,
        java.time.LocalDateTime createdAt,
        String businessStatus,
        String businessRejectReason,
        boolean isActive,
        // 이메일·비밀번호로 로그인하는 계정이면 true (간편 로그인 계정은 비밀번호 변경 대상이 아니다)
        boolean passwordLogin) {

    public static MemberProfileResponse from(Member member) {
        return new MemberProfileResponse(
                member.getId(),
                member.getEmail(),
                member.getNickname(),
                member.getProfileImageUrl(),
                member.getPhoneNumber(),
                member.getBirthDate(),
                member.getAddress(),
                member.getAddressDetail(),
                member.getPoint(),
                member.getRole(),
                member.getCreatedAt(),
                member.getBusinessInfo() == null ? null : member.getBusinessInfo().getStatus().name(),
                member.getBusinessInfo() == null ? null : member.getBusinessInfo().getRejectReason(),
                member.getRole() != RoleType.BIZ || (member.getBusinessInfo() != null && member.getBusinessInfo().getStatus() == com.kuji.backend.domain.member.enums.BusinessStatus.APPROVED),
                (member.getSocialType() == null || member.getSocialType() == com.kuji.backend.domain.member.enums.SocialType.LOCAL) && member.getPassword() != null);
    }
}