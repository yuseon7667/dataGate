package com.datagate.dataset.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.error.BusinessException;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.dataset.support.DatasetListFixture;
import com.datagate.dataset.support.QueryCounter;
import com.datagate.dataset.support.QueryCounter.Counted;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 데이터셋 단건 조회 서비스 (FR-03). @Transactional 없이 데이터를 커밋한 뒤 실제 요청처럼 새 트랜잭션에서 조회한다
 * (같은 영속성 컨텍스트에서 조회하면 컬럼 쿼리가 나가지 않아 쿼리 수를 제대로 셀 수 없다).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetDetailServiceTest {

    @Autowired
    DatasetService datasetService;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    private DatasetListFixture fixture;
    private Tenant tenantA;
    private Tenant tenantB;

    @BeforeEach
    void setUp() {
        fixture = new DatasetListFixture(tenantRepository, datasetRepository, jdbcTemplate);
        tenantA = fixture.tenant("detail-a");
        tenantB = fixture.tenant("detail-b");
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
    }

    @ParameterizedTest(name = "컬럼 {0}개")
    @ValueSource(ints = {0, 1, 30})
    @DisplayName("쿼리는 컬럼 수와 상관없이 2개 (데이터셋 1 + 컬럼 1)")
    void constantQueryCount(int columns) {
        Long id = fixture.datasets(tenantA, "A", 1, columns).get(0).getId();

        Counted<DatasetSummary> counted = new QueryCounter(entityManagerFactory).count(() -> getAsA(id));

        assertThat(counted.statements()).isEqualTo(2);
        assertThat(counted.result().columns()).hasSize(columns);
    }

    @Test
    @DisplayName("컬럼은 ordinal_position 순서이고 원본 헤더(sourceName)와 표준명(stdName)을 함께 준다")
    void columnsWithSourceName() {
        Dataset dataset = fixture.datasets(tenantA, "A", 1, 3).get(0);

        DatasetSummary result = getAsA(dataset.getId());

        assertThat(result.datasetId()).isEqualTo(dataset.getId());
        assertThat(result.name()).isEqualTo("A-1");
        assertThat(result.columns()).extracting(DatasetSummary.Column::ordinalPosition).containsExactly(1, 2, 3);
        assertThat(result.columns()).extracting(DatasetSummary.Column::sourceName).containsExactly("컬럼1", "컬럼2", "컬럼3");
        assertThat(result.columns()).extracting(DatasetSummary.Column::stdName).containsExactly("col_1", "col_2", "col_3");
    }

    @Test
    @DisplayName("다른 테넌트의 데이터셋과 없는 ID는 같은 404 (NOT_FOUND)")
    void otherTenantAndMissingAreNotFound() {
        Long idB = fixture.datasets(tenantB, "B", 1, 2).get(0).getId();

        for (Long id : new Long[]{idB, 999_999_999L}) {
            assertThatThrownBy(() -> getAsA(id))
                    .isInstanceOfSatisfying(BusinessException.class, e -> {
                        assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                        assertThat(e.getCode()).isEqualTo("NOT_FOUND");
                    });
        }
    }

    @Test
    @DisplayName("TenantContext가 없으면 필터가 꺼진 채 조회하지 않고 실패한다")
    void requiresTenantContext() {
        Long id = fixture.datasets(tenantA, "A", 1, 1).get(0).getId();

        assertThatThrownBy(() -> datasetService.get(id)).isInstanceOf(IllegalStateException.class);
    }

    private DatasetSummary getAsA(Long id) {
        return TenantContext.callAs(tenantA.getId(), () -> datasetService.get(id));
    }
}
