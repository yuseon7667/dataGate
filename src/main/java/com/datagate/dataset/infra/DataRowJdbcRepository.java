package com.datagate.dataset.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * data_row 적재·삭제. 10만 행 단위라 JPA 엔티티 대신 JdbcTemplate batchUpdate를 쓴다.
 *
 * <p>JPA의 persist는 행마다 엔티티를 1차 캐시에 올리고 INSERT를 따로 만들어서 대량 적재에 느리다.
 * batchUpdate는 SQL 하나에 값만 바꿔 묶어 보내고, rewriteBatchedStatements=true면 드라이버가
 * 여러 행짜리 INSERT 한 문장으로 다시 써서 DB 왕복이 배치당 1번으로 준다.
 *
 * <p>테넌트 필터(Hibernate Filter)는 JPA 쿼리에만 걸리고 여기 SQL에는 걸리지 않는다.
 * 호출하는 서비스가 테넌트 필터를 거친 조회(DatasetService.getOwned)로 소유를 확인한 데이터셋의 id만 넘긴다 (FR-03).
 */
@Repository
public class DataRowJdbcRepository {

    private static final String INSERT_SQL = "INSERT INTO data_row (dataset_id, row_no, payload) VALUES (?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public DataRowJdbcRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 한 번의 batchUpdate로 적재한다. 배치 크기는 호출하는 쪽이 rows 크기로 정한다. */
    public void insertBatch(long datasetId, List<DataRowRecord> rows) {
        if (rows.isEmpty()) {
            return;
        }
        List<Object[]> args = rows.stream()
                .map(row -> new Object[]{datasetId, row.rowNo(), row.payloadJson()})
                .toList();
        jdbcTemplate.batchUpdate(INSERT_SQL, args);
    }

    /** 재업로드 전에 기존 행을 모두 지운다. 지운 행 수를 돌려준다. */
    public int deleteByDatasetId(long datasetId) {
        return jdbcTemplate.update("DELETE FROM data_row WHERE dataset_id = ?", datasetId);
    }

    /** 적재할 한 행. payloadJson은 {"std_name": "원본 문자열", ...} 형태의 JSON 문자열이다. */
    public record DataRowRecord(long rowNo, String payloadJson) {
    }
}
