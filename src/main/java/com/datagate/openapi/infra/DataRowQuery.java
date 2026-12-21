package com.datagate.openapi.infra;

import com.datagate.openapi.domain.RowFilters;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Open API 행 조회: data_row를 필터·keyset으로 읽는다 (FR-08 PR B). data_row는 JPA 엔티티가 없어 테넌트 필터(FR-03)가 원래 걸리지 않는다.
 *
 * <p>지키는 것:
 * <ul>
 *   <li>모든 쿼리에 {@code dataset_id = ?}를 건다. 호출하는 서비스는 키의 데이터셋({@code OpenApiPrincipal.datasetId})이 PUBLISHED임을
 *       {@link OpenApiDatasetQuery}로 확인한 뒤 그 ID만 넘긴다</li>
 *   <li>SQL 문자열에는 고정된 조각만 붙인다. JSON 경로와 값은 모두 {@code ?} 파라미터다. 필터 컬럼은 서비스가 컬럼 목록으로 먼저 거른다</li>
 *   <li>같음 비교에 {@code COLLATE utf8mb4_0900_bin}(NO PAD)을 붙인다. JSON_UNQUOTE 결과는 utf8mb4_bin(PAD SPACE)이라
 *       그대로 두면 뒤 공백을 무시한다 (결정 B-I, JsonValueComparisonLearningTest)</li>
 * </ul>
 *
 * <p>성능: {@code dataset_id = ? AND row_no > ? ORDER BY row_no LIMIT n}은 PK 범위를 앞에서부터 읽다가 n개를 채우면 멈춘다.
 * 필터가 있으면 읽은 행마다 JSON을 비교하므로, 조건에 맞는 행이 드물면 데이터셋 끝까지 읽을 수 있다 (JSON 값 인덱스는 범위 밖).
 */
@Repository
public class DataRowQuery {

    private static final String FILTER_CONDITION = " AND JSON_UNQUOTE(JSON_EXTRACT(payload, ?)) = ? COLLATE utf8mb4_0900_bin";

    private final JdbcTemplate jdbcTemplate;

    public DataRowQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * @param afterRowNo 이 row_no보다 큰 행부터 (첫 페이지는 0)
     * @param limit      최대 행 수 (다음 페이지가 있는지 보려면 호출하는 쪽이 size + 1을 넘긴다)
     * @return row_no 오름차순. payload는 DB의 JSON 문자열 그대로
     */
    public List<RawRow> find(long datasetId, long afterRowNo, RowFilters filters, int limit) {
        StringBuilder sql = new StringBuilder("SELECT row_no, payload FROM data_row WHERE dataset_id = ? AND row_no > ?");
        List<Object> args = new ArrayList<>();
        args.add(datasetId);
        args.add(afterRowNo);
        for (Map.Entry<String, String> condition : filters.conditions().entrySet()) {
            sql.append(FILTER_CONDITION);
            args.add(jsonPath(condition.getKey()));
            args.add(condition.getValue());
        }
        sql.append(" ORDER BY row_no LIMIT ?");
        args.add(limit);
        return jdbcTemplate.query(sql.toString(),
                (rs, i) -> new RawRow(rs.getLong("row_no"), rs.getString("payload")),
                args.toArray());
    }

    /** std_name을 큰따옴표로 감싼 JSON 경로. std_name 규칙(영문 소문자·숫자·_)상 따옴표가 들어갈 일은 없지만 경로를 키 이름 하나로 고정한다. */
    static String jsonPath(String stdName) {
        if (stdName.indexOf('"') >= 0 || stdName.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("컬럼명에 쓸 수 없는 문자가 있습니다.");
        }
        return "$.\"" + stdName + "\"";
    }

    public record RawRow(long rowNo, String payloadJson) {
    }
}
