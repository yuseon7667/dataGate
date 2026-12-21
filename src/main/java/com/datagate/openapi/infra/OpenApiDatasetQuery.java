package com.datagate.openapi.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Open API 이용자가 키로 조회하는 데이터셋의 메타데이터와 컬럼 (FR-08). <b>테넌트 필터(FR-03)를 일부러 우회한다.</b>
 *
 * <p>우회 이유: 데이터셋은 소유 테넌트 것이고 호출자는 다른 테넌트 이용자다. Open API 요청은 TenantContext를 채우지 않고
 * 키가 가리키는 데이터셋 하나로 범위를 정한다 (결정 2·10, docs/handoff/open-api.md). 그래서 JdbcTemplate(필터가 걸리지 않음)로 읽는다.
 *
 * <p>지키는 것:
 * <ul>
 *   <li>모든 쿼리에 {@code status = 'PUBLISHED'}를 건다. 호출할 때마다 확인하므로 키 발급 뒤 폐기된 데이터셋도 바로 막힌다</li>
 *   <li>호출하는 서비스는 키의 데이터셋 ID({@code OpenApiPrincipal.datasetId})만 넘긴다. 요청 경로의 ID를 그대로 넘기지 않는다</li>
 *   <li>공개해도 되는 메타데이터(이름·버전·행 수·표준 컬럼명·타입)만 읽는다. 소유 테넌트 정보와 원본 헤더(source_name)는 내보내지 않는다</li>
 * </ul>
 * 같은 성격의 우회 경로로 apiapplication의 {@code PublishedDatasetQuery}(카탈로그·신청)가 있다. 두 곳 외에 Dataset 우회 쿼리를 만들지 않는다.
 */
@Repository
public class OpenApiDatasetQuery {

    private static final String PUBLISHED = "PUBLISHED";

    private final JdbcTemplate jdbcTemplate;

    public OpenApiDatasetQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** @return PUBLISHED가 아니거나 없으면 비어 있음 */
    public Optional<PublishedDataset> findPublished(long datasetId) {
        return jdbcTemplate.query("""
                        SELECT id, name, dataset_version, row_count
                          FROM dataset
                         WHERE id = ? AND status = ?
                        """,
                (rs, i) -> new PublishedDataset(rs.getLong("id"), rs.getString("name"),
                        rs.getInt("dataset_version"), rs.getLong("row_count")),
                datasetId, PUBLISHED).stream().findFirst();
    }

    /** 컬럼 순서대로. {@link #findPublished}로 PUBLISHED임을 확인한 데이터셋에만 부른다. */
    public List<PublishedColumn> findColumns(long datasetId) {
        return jdbcTemplate.query("""
                        SELECT ordinal_position, std_name, data_type
                          FROM dataset_column
                         WHERE dataset_id = ?
                         ORDER BY ordinal_position
                        """,
                (rs, i) -> new PublishedColumn(rs.getInt("ordinal_position"), rs.getString("std_name"), rs.getString("data_type")),
                datasetId);
    }

    public record PublishedDataset(long datasetId, String name, int datasetVersion, long rowCount) {
    }

    public record PublishedColumn(int ordinalPosition, String stdName, String dataType) {
    }
}
