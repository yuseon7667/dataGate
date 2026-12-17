package com.datagate.dataset.application;

import com.datagate.TestcontainersConfiguration;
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
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 데이터셋 목록 쿼리 수 (NFR-02 "후"). 전역 default_batch_fetch_size(100)가 켜진 상태에서
 * 데이터셋 수와 상관없이 쿼리 수가 일정한지 확인한다. "전" 수치는 {@link DatasetListNPlusOneTest}.
 *
 * <p>@Transactional을 걸지 않는다. 데이터를 커밋한 뒤 실제 요청처럼 서비스가 새 트랜잭션에서 조회해야
 * 컬럼 지연 로딩 쿼리가 실제로 나간다. 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetListQueryCountTest {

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
    private QueryCounter queryCounter;
    private Tenant tenantA;
    private Tenant tenantB;

    @BeforeEach
    void setUp() {
        fixture = new DatasetListFixture(tenantRepository, datasetRepository, jdbcTemplate);
        queryCounter = new QueryCounter(entityManagerFactory);
        tenantA = fixture.tenant("list-count-a");
        tenantB = fixture.tenant("list-count-b");
        // 다른 테넌트 데이터가 있어도 목록·count·컬럼 쿼리에 섞이지 않아야 한다
        fixture.datasets(tenantB, "B", 3, COLUMNS);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
    }

    @ParameterizedTest(name = "한 페이지 {0}개")
    @ValueSource(ints = {1, 10, 50, 100})
    @DisplayName("다음 페이지가 있으면 데이터셋 수와 상관없이 쿼리 3개 (목록 + count + 컬럼 IN)")
    void constantQueryCount(int size) {
        fixture.datasets(tenantA, "A", size + 1, COLUMNS);

        Counted<Page<DatasetSummary>> counted = queryCounter.count(() -> list(0, size));

        assertThat(counted.statements()).isEqualTo(3);
        Page<DatasetSummary> page = counted.result();
        assertThat(page.getContent()).hasSize(size)
                .allSatisfy(s -> assertThat(s.columns()).hasSize(COLUMNS));
        assertThat(page.getTotalElements()).isEqualTo(size + 1);
        assertThat(page.hasNext()).isTrue();
    }

    @Test
    @DisplayName("첫 페이지 결과가 size보다 적으면 Spring Data가 count를 생략해 쿼리 2개")
    void countSkippedOnShortFirstPage() {
        fixture.datasets(tenantA, "A", 5, COLUMNS);

        Counted<Page<DatasetSummary>> counted = queryCounter.count(() -> list(0, 20));

        assertThat(counted.statements()).isEqualTo(2);
        assertThat(counted.result().getTotalElements()).isEqualTo(5);
    }

    @Test
    @DisplayName("데이터셋이 없으면 빈 목록, 쿼리 1개 (count·컬럼 쿼리 없음). 다른 테넌트 데이터는 보이지 않는다")
    void emptyList() {
        Counted<Page<DatasetSummary>> counted = queryCounter.count(() -> list(0, 20));

        assertThat(counted.statements()).isEqualTo(1);
        assertThat(counted.result().getContent()).isEmpty();
        assertThat(counted.result().getTotalElements()).isZero();
        assertThat(counted.result().getTotalPages()).isZero();
    }

    @Test
    @DisplayName("페이지 경계: 21개를 20개씩 → 20개 / 1개 / 빈 페이지. 최근 생성 순(id 내림차순)")
    void pageBoundaries() {
        List<Long> ids = fixture.datasets(tenantA, "A", 21, 1).stream()
                .map(Dataset::getId).sorted(Comparator.reverseOrder()).toList();

        Page<DatasetSummary> first = list(0, 20);
        Page<DatasetSummary> second = list(1, 20);
        Page<DatasetSummary> third = list(2, 20);

        assertThat(first.getContent()).extracting(DatasetSummary::datasetId).containsExactlyElementsOf(ids.subList(0, 20));
        assertThat(first.hasNext()).isTrue();
        assertThat(second.getContent()).extracting(DatasetSummary::datasetId).containsExactly(ids.get(20));
        assertThat(second.hasNext()).isFalse();
        assertThat(third.getContent()).isEmpty();
        for (Page<DatasetSummary> page : List.of(first, second, third)) {
            assertThat(page.getTotalElements()).isEqualTo(21);
            assertThat(page.getTotalPages()).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("다른 테넌트 데이터셋은 목록과 totalElements에 들어가지 않는다")
    void onlyCurrentTenant() {
        List<Long> idsA = fixture.datasets(tenantA, "A", 2, COLUMNS).stream().map(Dataset::getId).toList();

        Page<DatasetSummary> page = list(0, 20);

        assertThat(page.getContent()).extracting(DatasetSummary::datasetId).containsExactlyInAnyOrderElementsOf(idsA);
        assertThat(page.getTotalElements()).isEqualTo(2);
    }

    @Test
    @DisplayName("컬럼은 배치 로딩해도 ordinal_position 순서이고, 컬럼 없는 데이터셋은 빈 목록이다")
    void columnsOrderedAndEmpty() {
        fixture.datasets(tenantA, "cols", 1, 3);
        fixture.datasets(tenantA, "empty", 1, 0);

        List<DatasetSummary> content = list(0, 20).getContent();

        assertThat(content.get(0).name()).isEqualTo("empty-1");
        assertThat(content.get(0).columns()).isEmpty();
        assertThat(content.get(1).columns()).extracting(DatasetSummary.Column::ordinalPosition).containsExactly(1, 2, 3);
        assertThat(content.get(1).columns()).extracting(DatasetSummary.Column::stdName)
                .containsExactly("col_1", "col_2", "col_3");
    }

    @Test
    @DisplayName("page 음수, size 0·101은 IllegalArgumentException (400). size 100은 허용")
    void invalidPaging() {
        assertThatThrownBy(() -> list(-1, 20)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> list(0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> list(0, DatasetService.MAX_PAGE_SIZE + 1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(list(0, DatasetService.MAX_PAGE_SIZE).getSize()).isEqualTo(DatasetService.MAX_PAGE_SIZE);
    }

    @Test
    @DisplayName("TenantContext가 없으면 필터가 꺼진 채 조회하지 않고 실패한다")
    void requiresTenantContext() {
        assertThatThrownBy(() -> datasetService.list(0, 20)).isInstanceOf(IllegalStateException.class);
    }

    private Page<DatasetSummary> list(int page, int size) {
        return TenantContext.callAs(tenantA.getId(), () -> datasetService.list(page, size));
    }
}
