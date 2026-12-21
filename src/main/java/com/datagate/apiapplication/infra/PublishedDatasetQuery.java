package com.datagate.apiapplication.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 다른 테넌트의 PUBLISHED 데이터셋을 읽는 곳 (FR-06 공개 카탈로그, 활용 신청). <b>테넌트 필터(FR-03)를 일부러 우회한다.</b>
 *
 * <p>우회 이유: Dataset 엔티티에는 {@code tenant_id = :tenantId} 필터가 걸려 다른 테넌트 데이터셋을 찾을 수도, 신청할 수도 없다.
 * 활용 신청은 다른 테넌트 데이터셋을 대상으로 하므로 JdbcTemplate(필터가 걸리지 않음)로 읽는다.
 * (결정 ①, docs/handoff/api-application.md)
 *
 * <p>지키는 것:
 * <ul>
 *   <li>모든 쿼리에 {@code status = 'PUBLISHED'}를 건다. DRAFT·DEPRECATED는 다른 테넌트에 보이지 않는다</li>
 *   <li>카탈로그에 내보내는 컬럼은 공개해도 되는 메타데이터(id·이름·소유 테넌트 이름·버전·행 수)뿐이다. 데이터 행은 읽지 않는다</li>
 *   <li>Dataset 필터를 우회하는 경로는 이 클래스 하나로 모은다. 격리 테스트(ApiApplicationIsolationTest)가 지킨다</li>
 * </ul>
 * dataset 테이블을 apiapplication 패키지에서 SQL로 직접 읽는다 (결정 D: dataset 기능 코드를 바꾸지 않음).
 */
@Repository
public class PublishedDatasetQuery {

    private static final String PUBLISHED = "PUBLISHED";

    private static final RowMapper<CatalogItem> CATALOG_MAPPER = (rs, i) -> new CatalogItem(
            rs.getLong("id"),
            rs.getString("name"),
            rs.getLong("tenant_id"),
            rs.getString("tenant_name"),
            rs.getInt("dataset_version"),
            rs.getLong("row_count"),
            toLocalDateTime(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public PublishedDatasetQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 요청 테넌트가 아닌 테넌트의 PUBLISHED 데이터셋 한 페이지 (최근 생성 순). 자기 테넌트 데이터셋은 신청할 수 없으므로 뺀다.
     */
    public List<CatalogItem> findPublished(long excludeTenantId, int offset, int limit) {
        return jdbcTemplate.query("""
                SELECT d.id, d.name, d.tenant_id, t.name AS tenant_name, d.dataset_version, d.row_count, d.updated_at
                  FROM dataset d
                  JOIN tenant t ON t.id = d.tenant_id
                 WHERE d.status = ? AND d.tenant_id <> ?
                 ORDER BY d.id DESC
                 LIMIT ? OFFSET ?
                """, CATALOG_MAPPER, PUBLISHED, excludeTenantId, limit, offset);
    }

    public long countPublished(long excludeTenantId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset WHERE status = ? AND tenant_id <> ?", Long.class, PUBLISHED, excludeTenantId);
        return count == null ? 0 : count;
    }

    /**
     * 신청 대상 데이터셋 행을 잠근다 ({@code SELECT ... FOR UPDATE}). 같은 데이터셋에 대한 신청을 한 줄로 세워
     * 동시 신청(버튼 두 번)으로 REQUESTED가 2건 생기는 것을 막는다. 잠금은 트랜잭션이 끝날 때 풀린다.
     *
     * <p><b>트랜잭션의 첫 쿼리로 불러야 한다.</b> MySQL REPEATABLE READ에서 일반 SELECT는 트랜잭션의 첫 일반 읽기 시점 스냅샷을 본다.
     * 이 잠금보다 먼저 일반 읽기가 있으면, 잠금을 기다린 뒤에도 앞 요청이 커밋한 신청을 못 보고 중복 저장한다.
     *
     * @return PUBLISHED가 아니거나 없으면 비어 있음
     */
    public Optional<LockedDataset> lockPublished(long datasetId) {
        List<LockedDataset> rows = jdbcTemplate.query(
                "SELECT id, tenant_id, status FROM dataset WHERE id = ? FOR UPDATE",
                (rs, i) -> new LockedDataset(rs.getLong("id"), rs.getLong("tenant_id"), rs.getString("status")),
                datasetId);
        return rows.stream().filter(d -> PUBLISHED.equals(d.status())).findFirst();
    }

    /**
     * 데이터셋이 지금 PUBLISHED인지 (잠그지 않음). 신청자가 키를 발급받을 때 쓴다 (FR-07).
     * 신청자에게는 소유 테넌트의 Dataset이 필터로 안 보여 {@code DatasetRepository}로 확인할 수 없다. 상태 하나만 읽는다.
     */
    public boolean isPublished(long datasetId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset WHERE id = ? AND status = ?", Integer.class, datasetId, PUBLISHED);
        return count != null && count > 0;
    }

    private static LocalDateTime toLocalDateTime(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    /** 카탈로그 한 줄. 공개해도 되는 메타데이터만 담는다. */
    public record CatalogItem(long datasetId, String name, long ownerTenantId, String ownerTenantName,
                              int datasetVersion, long rowCount, LocalDateTime updatedAt) {
    }

    /** 잠근 데이터셋. 신청 레코드에 소유 테넌트를 복사하는 데 쓴다. */
    public record LockedDataset(long datasetId, long ownerTenantId, String status) {
    }
}
