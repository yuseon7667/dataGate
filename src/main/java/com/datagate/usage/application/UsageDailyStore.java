package com.datagate.usage.application;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 집계 배치의 DB 쪽 (FR-10). 구현은 JdbcTemplate({@code JdbcUsageDailyStore}).
 * 모든 테넌트의 키를 다루므로 테넌트 필터가 걸리지 않는 경로다. TenantContext 없이(배치) 부른다.
 */
public interface UsageDailyStore {

    /** api_key에 있는 키만, 키 → 두 테넌트 ID. 없는 키는 결과에 없다. */
    Map<Long, KeyTenants> findKeyTenants(Collection<Long> apiKeyIds);

    /** (api_key_id, usage_date)가 있으면 call_count를 덮어쓰고 없으면 넣는다. 같은 값으로 다시 불러도 결과가 같다. */
    void upsert(LocalDate usageDate, List<DailyUsageRow> rows);

    record KeyTenants(long ownerTenantId, long applicantTenantId) {
    }

    record DailyUsageRow(long apiKeyId, long ownerTenantId, long applicantTenantId, long callCount) {
    }
}
