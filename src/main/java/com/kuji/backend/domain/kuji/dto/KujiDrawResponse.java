package com.kuji.backend.domain.kuji.dto;

import lombok.Builder;
import lombok.Getter;

import java.util.List;

@Getter
@Builder
public class KujiDrawResponse {
    private List<KujiItemResponse> results;
    private Integer totalRemaining;
    // 이 구매를 묶는 키. 개봉 완료 처리(POST /api/kuji/draws/opened)에 사용한다.
    private String requestKey;
}
