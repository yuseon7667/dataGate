package com.datagate.export.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.openapi.domain.RowFilters;
import com.datagate.openapi.infra.DataRowQuery;
import com.datagate.openapi.infra.OpenApiDatasetQuery;
import com.datagate.openapi.support.OpenApiFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 학습 테스트 (FR-11 PR B, 결정 4): 행을 여러 번 나눠 읽는 도중 데이터셋이 재업로드되면 어떤 버전이 보이는지 확인한다.
 *
 * <p>궁금했던 것:
 * <ul>
 *   <li>읽기 트랜잭션 하나(REPEATABLE READ)면 행이 DELETE 후 다시 INSERT돼도 끝까지 처음 버전만 보이는지</li>
 *   <li>읽기 트랜잭션이 열려 있어도 재업로드가 막히지 않고 커밋되는지</li>
 *   <li>스냅샷이 정해지는 때가 트랜잭션 시작인지 첫 SELECT인지</li>
 * </ul>
 * 재업로드는 다른 스레드에서 실제 업로드 API로 한다. 같은 스레드면 열려 있는 읽기 트랜잭션에 참여해 버린다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ExportSnapshotLearningTest {

    private static final String TENANT = "exp-snap-p";
    private static final String V1 = "id,name\n1,old\n2,old\n3,old\n4,old\n";
    private static final String V2 = "id,name\n1,new\n2,new\n3,new\n4,new\n5,new\n";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    OpenApiDatasetQuery datasetQuery;

    @Autowired
    DataRowQuery dataRowQuery;

    private OpenApiFixture fixture;
    private TransactionTemplate readTransaction;
    private String owner;
    private Long dataset;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        readTransaction = new TransactionTemplate(transactionManager);
        readTransaction.setReadOnly(true);
        owner = fixture.ownerToken(TENANT);
        dataset = fixture.publishedDataset(owner, "스냅샷 확인", V1);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp(TENANT);
    }

    @Test
    @DisplayName("읽기 트랜잭션 하나로 읽으면 도중에 재업로드가 커밋돼도 버전과 행 모두 처음 것만 보인다")
    void singleTransactionSeesOneVersion() {
        int before = version();

        readTransaction.executeWithoutResult(status -> {
            assertThat(version()).isEqualTo(before);
            assertThat(payloads(0, 2)).hasSize(2).allMatch(p -> p.contains("old"));

            reuploadInOtherThread();

            assertThat(payloads(2, 10)).hasSize(2).allMatch(p -> p.contains("old"));
            assertThat(version()).isEqualTo(before);
        });

        assertThat(version()).isEqualTo(before + 1);
        assertThat(payloads(0, 10)).hasSize(5).allMatch(p -> p.contains("new"));
    }

    @Test
    @DisplayName("비교: 묶음마다 트랜잭션이 다르면 앞은 옛 버전, 뒤는 새 버전으로 섞인다")
    void separateTransactionsMixVersions() {
        List<String> first = readTransaction.execute(status -> payloads(0, 2));
        reuploadInOtherThread();
        List<String> second = readTransaction.execute(status -> payloads(2, 10));

        assertThat(first).hasSize(2).allMatch(p -> p.contains("old"));
        assertThat(second).hasSize(3).allMatch(p -> p.contains("new"));
    }

    @Test
    @DisplayName("스냅샷은 트랜잭션 시작이 아니라 첫 SELECT에서 정해진다. 첫 SELECT 전에 커밋된 재업로드는 보인다")
    void snapshotStartsAtFirstSelect() {
        int before = version();

        readTransaction.executeWithoutResult(status -> {
            reuploadInOtherThread();
            assertThat(version()).isEqualTo(before + 1);
            assertThat(payloads(0, 10)).hasSize(5).allMatch(p -> p.contains("new"));
        });
    }

    private int version() {
        return datasetQuery.findPublished(dataset).orElseThrow().datasetVersion();
    }

    private List<String> payloads(long afterRowNo, int limit) {
        return dataRowQuery.find(dataset, afterRowNo, RowFilters.none(), limit).stream()
                .map(DataRowQuery.RawRow::payloadJson)
                .toList();
    }

    /** 커밋될 때까지 기다린다. 읽기 트랜잭션에 막히면 시간 초과로 실패한다. */
    private void reuploadInOtherThread() {
        CompletableFuture.runAsync(() -> {
            try {
                fixture.upload(owner, dataset, V2);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).orTimeout(20, TimeUnit.SECONDS).join();
    }
}
