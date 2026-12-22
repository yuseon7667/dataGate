package com.datagate.openapi.domain;

import com.datagate.tenant.domain.TenantPlan;

/**
 * API 키로 인증된 Open API 호출자 (FR-08). 키 하나는 활용 신청 하나 = 데이터셋 하나에 묶인다.
 *
 * <p>Open API 요청은 TenantContext를 채우지 않는다 (결정 2, docs/handoff/open-api.md).
 * 조회 범위는 테넌트가 아니라 이 {@code datasetId}다.
 *
 * @param apiKeyId  인증에 쓴 키 (FR-09 사용량 제한에서 키별로 센다)
 * @param datasetId 이 키로 조회할 수 있는 유일한 데이터셋
 * @param plan      키를 신청한 테넌트의 요금제. 하루 호출 한도를 정한다 (FR-09 결정 1)
 */
public record OpenApiPrincipal(long apiKeyId, long datasetId, TenantPlan plan) {

    public boolean canAccess(long requestedDatasetId) {
        return datasetId == requestedDatasetId;
    }
}
