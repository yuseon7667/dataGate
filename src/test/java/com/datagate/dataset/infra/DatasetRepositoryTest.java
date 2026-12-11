package com.datagate.dataset.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetColumn;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManager;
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

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V3 스키마(Flyway)와 Dataset·DatasetColumn 매핑, DB 제약조건, cascade·orphanRemoval, @Version을 실제 MySQL에서 확인한다.
 * 각 테스트는 @Transactional로 끝나면 롤백된다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class DatasetRepositoryTest {

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    EntityManager em;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant tenantA;
    private Tenant tenantB;

    @BeforeEach
    void setUp() {
        tenantA = tenantRepository.save(new Tenant("테넌트A", "tenant-a", TenantPlan.FREE));
        tenantB = tenantRepository.save(new Tenant("테넌트B", "tenant-b", TenantPlan.PRO));
    }

    @Test
    @DisplayName("저장하면 기본값과 생성·수정 일시가 들어가고, 상태는 문자열, 락 버전은 0으로 시작한다")
    void saveDefaults() {
        Dataset saved = datasetRepository.saveAndFlush(new Dataset(tenantA, "따릉이 대여소"));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();
        assertThat(saved.getLockVersion()).isZero();

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, dataset_version, lock_version, row_count FROM dataset WHERE id = ?", saved.getId());
        assertThat(row.get("status")).isEqualTo("DRAFT");
        assertThat(((Number) row.get("dataset_version")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("lock_version")).longValue()).isZero();
        assertThat(((Number) row.get("row_count")).longValue()).isZero();
    }

    @Test
    @DisplayName("SQL로 기본값 컬럼을 생략하면 DB 기본값(DRAFT, 1, 0, 0)이 들어간다")
    void databaseDefaults() {
        jdbcTemplate.update("INSERT INTO dataset (tenant_id, name, created_at, updated_at) VALUES (?, 'raw', NOW(), NOW())",
                tenantA.getId());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, dataset_version, lock_version, row_count FROM dataset WHERE name = 'raw'");
        assertThat(row.get("status")).isEqualTo("DRAFT");
        assertThat(((Number) row.get("dataset_version")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("lock_version")).longValue()).isZero();
        assertThat(((Number) row.get("row_count")).longValue()).isZero();
    }

    @Test
    @DisplayName("같은 테넌트에서 대소문자만 다른 이름은 existsBy가 찾고, UNIQUE 제약에도 걸린다")
    void duplicateNameIgnoringCase() {
        datasetRepository.saveAndFlush(new Dataset(tenantA, "Sales"));

        assertThat(datasetRepository.existsByTenantIdAndName(tenantA.getId(), "sales")).isTrue();
        assertThat(datasetRepository.existsByTenantIdAndName(tenantB.getId(), "Sales")).isFalse();
        assertThatThrownBy(() -> datasetRepository.saveAndFlush(new Dataset(tenantA, "SALES")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("다른 테넌트에서는 같은 이름을 쓸 수 있다")
    void sameNameInOtherTenant() {
        datasetRepository.saveAndFlush(new Dataset(tenantA, "Sales"));
        datasetRepository.saveAndFlush(new Dataset(tenantB, "Sales"));

        assertThat(datasetRepository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("데이터셋을 저장하면 컬럼도 함께 저장되고, 다시 읽으면 순서대로 나온다")
    void cascadePersistAndOrder() {
        Dataset dataset = new Dataset(tenantA, "대여 이력");
        dataset.addColumn("반납일시", "rtn_dt", ColumnDataType.DATETIME, 2);
        dataset.addColumn("대여소코드", "stn_cd", ColumnDataType.STRING, 1);
        Long id = datasetRepository.saveAndFlush(dataset).getId();
        em.clear();

        Dataset found = datasetRepository.findById(id).orElseThrow();

        assertThat(found.getColumns()).extracting(DatasetColumn::getStdName).containsExactly("stn_cd", "rtn_dt");
        assertThat(found.getColumns()).allSatisfy(c -> assertThat(c.getCreatedAt()).isNotNull());
        String dataType = jdbcTemplate.queryForObject(
                "SELECT data_type FROM dataset_column WHERE std_name = 'rtn_dt'", String.class);
        assertThat(dataType).isEqualTo("DATETIME");
    }

    @Test
    @DisplayName("컬렉션에서 뺀 컬럼은 DB에서도 지워진다 (orphanRemoval)")
    void orphanRemoval() {
        Dataset dataset = new Dataset(tenantA, "대여 이력");
        dataset.addColumn("대여소코드", "stn_cd", ColumnDataType.STRING, 1);
        Long id = datasetRepository.saveAndFlush(dataset).getId();

        datasetRepository.findById(id).orElseThrow().clearColumns();
        em.flush();

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_column WHERE dataset_id = ?", Integer.class, id);
        assertThat(count).isZero();
    }

    @Test
    @DisplayName("같은 데이터셋에 원본 컬럼명이 겹치면 UNIQUE 제약에 걸린다")
    void duplicateSourceName() {
        Dataset dataset = new Dataset(tenantA, "대여 이력");
        dataset.addColumn("대여소", "stn_nm", ColumnDataType.STRING, 1);
        dataset.addColumn("대여소", "stn_cd", ColumnDataType.STRING, 2);

        assertThatThrownBy(() -> datasetRepository.saveAndFlush(dataset))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("같은 데이터셋에 표준 컬럼명이 겹치면 UNIQUE 제약에 걸린다")
    void duplicateStdName() {
        Dataset dataset = new Dataset(tenantA, "대여 이력");
        dataset.addColumn("대여소명", "stn_nm", ColumnDataType.STRING, 1);
        dataset.addColumn("대여소 이름", "stn_nm", ColumnDataType.STRING, 2);

        assertThatThrownBy(() -> datasetRepository.saveAndFlush(dataset))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("다른 데이터셋끼리는 같은 컬럼명을 쓸 수 있다")
    void sameColumnNameInOtherDataset() {
        Dataset first = new Dataset(tenantA, "첫째");
        first.addColumn("대여소명", "stn_nm", ColumnDataType.STRING, 1);
        Dataset second = new Dataset(tenantA, "둘째");
        second.addColumn("대여소명", "stn_nm", ColumnDataType.STRING, 1);

        datasetRepository.saveAndFlush(first);
        datasetRepository.saveAndFlush(second);

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM dataset_column", Integer.class);
        assertThat(count).isEqualTo(2);
    }

    @Test
    @DisplayName("데이터셋 필드를 수정하면 lock_version이 1 오른다 (@Version)")
    void lockVersionIncrements() {
        Dataset dataset = new Dataset(tenantA, "대여 이력");
        Long id = datasetRepository.saveAndFlush(dataset).getId();
        assertThat(dataset.getLockVersion()).isZero();

        // 아직 수정 메서드가 없어서(상태 전이는 12/13) 컬럼 추가로 Dataset의 변경을 만든다.
        // 컬렉션 변경도 소유 엔티티의 버전을 올린다 (Hibernate 기본 동작, @OptimisticLock(excluded) 없음).
        dataset.addColumn("대여소코드", "stn_cd", ColumnDataType.STRING, 1);
        datasetRepository.saveAndFlush(dataset);

        Long lockVersion = jdbcTemplate.queryForObject("SELECT lock_version FROM dataset WHERE id = ?", Long.class, id);
        assertThat(lockVersion).isEqualTo(1L);
    }

    @Test
    @DisplayName("존재하지 않는 테넌트나 데이터셋을 가리키면 FK 제약에 걸린다")
    void foreignKeys() {
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO dataset (tenant_id, name, created_at, updated_at) VALUES (?, 'x', NOW(), NOW())", -1L))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO dataset_column (dataset_id, source_name, std_name, data_type, ordinal_position, created_at) "
                        + "VALUES (?, 'x', 'x', 'STRING', 1, NOW())", -1L))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
