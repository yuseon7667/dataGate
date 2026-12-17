package com.datagate.dataset.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DataRowJdbcRepository.DataRowRecord;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V4 data_row 스키마와 JdbcTemplate 배치 적재를 실제 MySQL에서 확인한다.
 * 각 테스트는 @Transactional로 끝나면 롤백된다 (JdbcTemplate도 같은 트랜잭션·커넥션을 쓴다).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class DataRowJdbcRepositoryTest {

    @Autowired
    DataRowJdbcRepository dataRowRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Dataset dataset;

    @BeforeEach
    void setUp() {
        Tenant tenant = tenantRepository.save(new Tenant("테넌트A", "tenant-a", TenantPlan.FREE));
        dataset = datasetRepository.saveAndFlush(new Dataset(tenant, "대여소"));
    }

    @Test
    @DisplayName("배치로 넣은 행이 행 번호와 JSON payload 그대로 저장된다")
    void insertBatch() {
        dataRowRepository.insertBatch(dataset.getId(), List.of(
                new DataRowRecord(1, "{\"station_nm\": \"여의도\", \"rack_cnt\": \"10\"}"),
                new DataRowRecord(2, "{\"station_nm\": \"강남\", \"rack_cnt\": \"\"}")));

        assertThat(countRows()).isEqualTo(2);
        String name = jdbcTemplate.queryForObject(
                "SELECT payload->>'$.station_nm' FROM data_row WHERE dataset_id = ? AND row_no = 2",
                String.class, dataset.getId());
        assertThat(name).isEqualTo("강남");
    }

    @Test
    @DisplayName("빈 목록이면 아무것도 하지 않는다")
    void insertEmpty() {
        dataRowRepository.insertBatch(dataset.getId(), List.of());

        assertThat(countRows()).isZero();
    }

    @Test
    @DisplayName("rewriteBatchedStatements가 켜져 있어 1,000행 배치가 INSERT 문 1개로 실행된다")
    void batchIsRewrittenToSingleStatement() {
        List<DataRowRecord> rows = LongStream.rangeClosed(1, 1000)
                .mapToObj(no -> new DataRowRecord(no, "{\"n\": \"" + no + "\"}"))
                .toList();

        // 같은 트랜잭션이라 같은 커넥션(세션)이다. Com_insert는 세션에서 실행된 INSERT 문 수
        long before = comInsert();
        dataRowRepository.insertBatch(dataset.getId(), rows);
        long executed = comInsert() - before;

        assertThat(countRows()).isEqualTo(1000);
        // 꺼져 있으면 1000. 드라이버가 max_allowed_packet에 맞춰 나눌 수 있어 5개까지 허용한다
        assertThat(executed).isBetween(1L, 5L);
    }

    @Test
    @DisplayName("같은 데이터셋에 같은 행 번호는 PK 위반")
    void duplicateRowNo() {
        dataRowRepository.insertBatch(dataset.getId(), List.of(new DataRowRecord(1, "{}")));

        assertThatThrownBy(() -> dataRowRepository.insertBatch(dataset.getId(), List.of(new DataRowRecord(1, "{}"))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("JSON이 아닌 payload와 없는 데이터셋은 DB가 거부한다")
    void invalidPayloadAndForeignKey() {
        assertThatThrownBy(() -> dataRowRepository.insertBatch(dataset.getId(), List.of(new DataRowRecord(1, "not json"))))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> dataRowRepository.insertBatch(999_999L, List.of(new DataRowRecord(1, "{}"))))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("deleteByDatasetId는 해당 데이터셋 행만 지운다")
    void deleteByDatasetId() {
        Dataset other = datasetRepository.saveAndFlush(new Dataset(dataset.getTenant(), "다른 데이터셋"));
        dataRowRepository.insertBatch(dataset.getId(), List.of(new DataRowRecord(1, "{}"), new DataRowRecord(2, "{}")));
        dataRowRepository.insertBatch(other.getId(), List.of(new DataRowRecord(1, "{}")));

        int deleted = dataRowRepository.deleteByDatasetId(dataset.getId());

        assertThat(deleted).isEqualTo(2);
        assertThat(countRows()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM data_row WHERE dataset_id = ?", Long.class, other.getId()))
                .isEqualTo(1);
    }

    private long countRows() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM data_row WHERE dataset_id = ?", Long.class, dataset.getId());
    }

    private long comInsert() {
        return jdbcTemplate.query("SHOW SESSION STATUS LIKE 'Com_insert'",
                rs -> rs.next() ? rs.getLong("Value") : 0L);
    }
}
