// 결제·추첨은 끝났지만 아직 개봉 연출을 보지 않은 구매 한 건을 담는다.
package com.kuji.backend.domain.kuji.dto;

import lombok.Builder;
import lombok.Getter;

import java.util.List;

@Getter
@Builder
public class UnopenedDrawResponse {
    private String requestKey;
    private Long boardId;
    private String boardTitle;
    private List<KujiItemResponse> results;
}
