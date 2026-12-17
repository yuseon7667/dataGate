package com.datagate.dataset.infra;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.datagate.TestcontainersConfiguration;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetColumn;
import com.datagate.dataset.support.DatasetListFixture;
import com.datagate.dataset.support.QueryCounter;
import com.datagate.dataset.support.QueryCounter.Counted;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * [학습] 목록 조회 방식 비교 (NFR-02). 운영 코드는 배치 로딩({@link DatasetRepository#findVisible})을 쓰고,
 * 컬렉션 fetch join은 여기서만 JPQL로 확인한다.
 *
 * <p>테넌트 필터는 Dataset에만 있고 DatasetColumn에는 없다. fetch join했을 때 루트 조건이 컬럼까지 제한하는지 실제로 확인한다.
 * @Transactional 없이 데이터를 커밋하고, 조회는 TenantContext를 채운 뒤 새 트랜잭션에서 한다(실제 요청 경로).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetListFetchStrategyTest {

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManager em;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Autowired
    PlatformTransactionManager transactionManager;

    private DatasetListFixture fixture;
    private Tenant tenantA;
    private List<Dataset> datasetsA;
    private List<Dataset> datasetsB;

    @BeforeEach
    void setUp() {
        fixture = new DatasetListFixture(tenantRepository, datasetRepository, jdbcTemplate);
        tenantA = fixture.tenant("fetch-a");
        Tenant tenantB = fixture.tenant("fetch-b");
        datasetsA = fixture.datasets(tenantA, "A", 3, 4);
        datasetsB = fixture.datasets(tenantB, "B", 2, 4);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp();
    }

    @Test
    @DisplayName("컬렉션 fetch join(페이징 없음)은 쿼리 1개이고, 루트 Dataset 필터 때문에 B의 컬럼이 섞이지 않는다")
    void fetchJoinRespectsTenantFilter() {
        Counted<List<Dataset>> counted = new QueryCounter(entityManagerFactory).count(() -> inTenantA(() -> {
            List<Dataset> result = em.createQuery(
                            "select d from Dataset d join fetch d.columns order by d.id", Dataset.class)
                    .getResultList();
            result.forEach(d -> d.getColumns().size()); // 이미 로딩됨: 추가 쿼리 없음
            return result;
        }));

        assertThat(counted.statements()).isEqualTo(1);
        assertThat(counted.result()).extracting(Dataset::getId)
                .containsExactlyElementsOf(datasetsA.stream().map(Dataset::getId).toList());
        // Hibernate 6+는 fetch join으로 늘어난 루트 행을 알아서 합친다 (distinct 불필요)
        assertThat(counted.result()).allSatisfy(d -> {
            assertThat(d.getTenant().getId()).isEqualTo(tenantA.getId());
            assertThat(d.getColumns()).extracting(DatasetColumn::getOrdinalPosition).containsExactly(1, 2, 3, 4);
        });
    }

    @Test
    @DisplayName("[학습] Hibernate 7.4 + MySQL: 컬렉션 fetch join + 페이징은 LIMIT을 derived table(서브쿼리)로 내려 DB에서 페이징한다")
    void fetchJoinWithPagingPushedToDerivedTable() {
        List<String> sqls = new ArrayList<>();
        Counted<List<Dataset>> counted = captureSql(sqls, () -> new QueryCounter(entityManagerFactory).count(() ->
                inTenantA(() -> {
                    List<Dataset> result = em.createQuery(
                                    "select d from Dataset d join fetch d.columns order by d.id", Dataset.class)
                            .setFirstResult(1)
                            .setMaxResults(2)
                            .getResultList();
                    result.forEach(d -> d.getColumns().size());
                    return result;
                })));

        sqls.forEach(sql -> System.out.println("[NFR-02] fetch join + paging SQL: " + sql));
        assertThat(counted.statements()).isEqualTo(1);
        // 행(데이터셋 × 컬럼)이 아니라 데이터셋 단위로 잘렸다: 2번째·3번째 데이터셋, 컬럼은 전부
        assertThat(counted.result()).extracting(Dataset::getId)
                .containsExactly(datasetsA.get(1).getId(), datasetsA.get(2).getId());
        assertThat(counted.result()).allSatisfy(d -> assertThat(d.getColumns()).hasSize(4));
        assertThat(sqls).singleElement().satisfies(sql -> {
            assertThat(sql).containsIgnoringCase("from (select");
            assertThat(sql).containsIgnoringCase("limit");
        });
    }

    @Test
    @DisplayName("derived table로 못 내리는 경우(컬렉션 필드로 먼저 정렬)는 메모리 페이징이 되므로 fail_on_pagination_over_collection_fetch로 예외가 난다")
    void inMemoryPagingFails() {
        assertThatThrownBy(() -> inTenantA(() -> em.createQuery(
                                "select d from Dataset d join fetch d.columns c order by c.ordinalPosition, d.id", Dataset.class)
                        .setFirstResult(0)
                        .setMaxResults(2)
                        .getResultList()))
                .hasStackTraceContaining("fail_on_pagination_over_collection_fetch");
    }

    @Test
    @DisplayName("[학습] DatasetColumn을 직접 조회하면 필터가 없어 B의 컬럼도 보인다 → 컬럼은 필터된 Dataset을 거쳐서만 읽는다")
    void columnQueryIsNotFiltered() {
        List<Long> allDatasetIds = Stream.concat(datasetsA.stream(), datasetsB.stream())
                .map(Dataset::getId).toList();

        // c.dataset.id는 FK 컬럼이라 dataset을 조인하지 않는다 → 필터가 붙을 곳이 없다
        long visibleColumns = inTenantA(() -> em.createQuery(
                        "select count(c) from DatasetColumn c where c.dataset.id in :ids", Long.class)
                .setParameter("ids", allDatasetIds)
                .getSingleResult());

        assertThat(visibleColumns).isEqualTo(3 * 4 + 2 * 4);
    }

    /** org.hibernate.SQL 로그(Hibernate가 실행하는 SQL)를 잠깐 DEBUG로 켜서 모은다. */
    private static <T> T captureSql(List<String> sink, Supplier<T> action) {
        Logger logger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try {
            return action.get();
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(appender);
            appender.list.forEach(e -> sink.add(e.getFormattedMessage().replaceAll("\\s+", " ").strip()));
        }
    }

    private <T> T inTenantA(Supplier<T> action) {
        return TenantContext.callAs(tenantA.getId(), () -> new TransactionTemplate(transactionManager)
                .execute(status -> action.get()));
    }
}
