package com.datagate.usage.infra;

import com.datagate.usage.application.UsageDailyStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 집계 배치의 DB 접근 (FR-10). <b>테넌트 필터가 걸리지 않는 경로</b>(JdbcTemplate)다.
 * 이유: 배치는 모든 테넌트의 키를 한 번에 처리한다(TenantContext 없음). 요청 경로에서 부르지 않는다
 * ({@code UsageAggregationService}가 TenantContext가 있으면 거부).
 */
@Repository
class JdbcUsageDailyStore implements UsageDailyStore {

    /**
     * 행 별칭({@code AS new})으로 쓴다. {@code VALUES(col)}은 MySQL 8.4에서 경고 1287(deprecated)이 난다 (학습 테스트 {@code UpsertLearningTest}).
     * 테넌트 컬럼은 키마다 고정이라 call_count만 덮어쓴다.
     */
    private static final String UPSERT = """
            INSERT INTO usage_daily (api_key_id, usage_date, owner_tenant_id, applicant_tenant_id, call_count)
            VALUES (?, ?, ?, ?, ?) AS new
            ON DUPLICATE KEY UPDATE call_count = new.call_count
            """;

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    JdbcUsageDailyStore(JdbcTemplate jdbcTemplate, NamedParameterJdbcTemplate namedJdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = namedJdbcTemplate;
    }

    @Override
    public Map<Long, KeyTenants> findKeyTenants(Collection<Long> apiKeyIds) {
        Map<Long, KeyTenants> result = new HashMap<>();
        if (apiKeyIds.isEmpty()) {
            return result;
        }
        namedJdbcTemplate.query(
                "SELECT id, owner_tenant_id, applicant_tenant_id FROM api_key WHERE id IN (:ids)",
                Map.of("ids", apiKeyIds),
                rs -> {
                    result.put(rs.getLong("id"),
                            new KeyTenants(rs.getLong("owner_tenant_id"), rs.getLong("applicant_tenant_id")));
                });
        return result;
    }

    /**
     * 한 번의 batchUpdate로 보낸다 (DataRowJdbcRepository와 같은 방식). 하루에 호출된 키 수만큼이라 나누지 않는다.
     * 영향 행 수는 보지 않는다: rewriteBatchedStatements에서는 모두 SUCCESS_NO_INFO(-2)다 (학습 테스트).
     */
    @Override
    public void upsert(LocalDate usageDate, List<DailyUsageRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        List<Object[]> args = rows.stream()
                .map(row -> new Object[]{row.apiKeyId(), usageDate, row.ownerTenantId(), row.applicantTenantId(), row.callCount()})
                .toList();
        jdbcTemplate.batchUpdate(UPSERT, args);
    }
}
