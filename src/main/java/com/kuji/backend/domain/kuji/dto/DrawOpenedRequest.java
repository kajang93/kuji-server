// 개봉 연출을 끝낸 구매를 서버에 알리는 요청.
package com.kuji.backend.domain.kuji.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@NoArgsConstructor
public class DrawOpenedRequest {
    private String requestKey;
}
