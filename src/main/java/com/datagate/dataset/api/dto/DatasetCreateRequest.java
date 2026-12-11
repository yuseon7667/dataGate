package com.datagate.dataset.api.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 데이터셋 생성 요청. 테넌트는 받지 않는다 (요청자 토큰의 tenantId를 쓴다).
 * 길이(200자)는 앞뒤 공백을 뺀 기준이라 Dataset.normalizeName에서 한 번만 검증한다.
 */
public record DatasetCreateRequest(@NotBlank String name) {
}
