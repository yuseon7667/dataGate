package com.datagate.dataset.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.tenant.TenantContext;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N+1 재현 (NFR-02 "전"). 이 클래스에서만 default_batch_fetch_size를 1로 낮춰 배치 로딩을 끈다.
 * 설정 파일은 바꾸지 않으므로 다른 테스트와 운영은 전역 값(100)을 그대로 쓴다.
 *
 * <p>properties가 달라 스프링 컨텍스트(와 MySQL 컨테이너)가 하나 더 뜬다. 대신 "전" 수치가 assert로 코드에 남는다.
 * 같은 데이터·같은 서비스 호출의 "후" 수치는 {@link DatasetListQueryCountTest}.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.default_batch_fetch_size=1")
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetListNPlusOneTest {

    private static final int COLUMNS = 5;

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
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        fixture = new DatasetListFixture(tenantRepository, datasetRepository, jdbcTemplate);
        tenant = fixture.tenant("list-nplus1");
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
    }

    @ParameterizedTest(name = "한 페이지 {0}개 → 쿼리 2 + {0}")
    @ValueSource(ints = {1, 10, 50, 100})
    @DisplayName("배치 로딩을 끄면 데이터셋마다 컬럼 쿼리가 하나씩 나간다 (목록 + count + 컬럼 N)")
    void nPlusOne(int size) {
        fixture.datasets(tenant, "N", size + 1, COLUMNS);

        Counted<Page<DatasetSummary>> counted = new QueryCounter(entityManagerFactory)
                .count(() -> TenantContext.callAs(tenant.getId(), () -> datasetService.list(0, size)));

        System.out.printf("[NFR-02] batch off: page size %d → %d statements%n", size, counted.statements());
        assertThat(counted.statements()).isEqualTo(2 + size);
        assertThat(counted.result().getContent()).allSatisfy(s -> assertThat(s.columns()).hasSize(COLUMNS));
    }
}
