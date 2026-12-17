package com.datagate.dataset.perf;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.application.CsvInput;
import com.datagate.dataset.application.DatasetUploadResult;
import com.datagate.dataset.application.DatasetService;
import com.datagate.dataset.application.DatasetUploadService;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DataRowJdbcRepository;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 10만 행 CSV 업로드 시간 측정 공통 부분 (FR-04 완료 기준). ./gradlew perfTest 로만 실행된다.
 *
 * <p>배치 크기마다 컨텍스트를 새로 띄우지 않으려고 서비스를 직접 만들고, @Transactional 대신 TransactionTemplate으로 같은 트랜잭션을 건다.
 * JdbcTemplate은 JPA 트랜잭션이 잡은 커넥션을 그대로 쓰므로 운영 코드와 같은 경로다.
 * 측정은 로컬 Testcontainers MySQL에서 1회씩이라 절대값보다 조건 간 비교로 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Tag("perf")
abstract class DatasetUploadPerfSupport {

    static final int ROWS = 100_000;
    static final int[] BATCH_SIZES = {500, 1_000, 5_000};

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    DatasetService datasetService;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    EntityManager em;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    PlatformTransactionManager transactionManager;

    @TempDir
    Path tempDir;

    private Tenant tenant;

    @BeforeEach
    void createTenant() {
        tenant = tenantRepository.save(new Tenant("성능 측정", "perf-" + System.nanoTime() % 1_000_000, TenantPlan.FREE));
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE r FROM data_row r JOIN dataset d ON d.id = r.dataset_id WHERE d.tenant_id = ?", tenant.getId());
        jdbcTemplate.update("DELETE c FROM dataset_column c JOIN dataset d ON d.id = c.dataset_id WHERE d.tenant_id = ?", tenant.getId());
        jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", tenant.getId());
        jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", tenant.getId());
    }

    /** 배치 크기별로 10만 행을 새 데이터셋에 적재하고 시간을 출력한다. 첫 번째는 JIT 예열용 1만 행. */
    void measure(String label) throws IOException {
        Path csv = writeCsv(ROWS);
        long fileBytes = Files.size(csv);
        upload(writeCsv(10_000), 1_000, "warm-up");

        System.out.printf("%n[perf] %s, %,d rows, %.1f MB%n", label, ROWS, fileBytes / 1024.0 / 1024.0);
        System.out.println("[perf] | round | batch | scanMs | loadMs | totalMs | rows/s |");
        // 실행 순서가 뒤일수록 예열 효과로 빨라질 수 있어, 순방향·역방향 두 번 재서 순서 효과와 배치 크기 효과를 구분한다
        int[] reversed = java.util.stream.IntStream.range(0, BATCH_SIZES.length)
                .map(i -> BATCH_SIZES[BATCH_SIZES.length - 1 - i]).toArray();
        int round = 0;
        for (int[] order : new int[][]{BATCH_SIZES, reversed}) {
            round++;
            for (int batchSize : order) {
                DatasetUploadResult r = upload(csv, batchSize, "r" + round + "-batch-" + batchSize);
                assertThat(r.rowCount()).isEqualTo(ROWS);
                System.out.printf("[perf] | %d | %,d | %,d | %,d | %,d | %,d |%n",
                        round, batchSize, r.scanMs(), r.loadMs(), r.totalMs(), ROWS * 1000L / Math.max(1, r.totalMs()));
            }
        }
    }

    private DatasetUploadResult upload(Path csv, int batchSize, String name) {
        Dataset dataset = datasetRepository.save(new Dataset(tenant, name));
        DatasetUploadService service = new DatasetUploadService(
                datasetService, new DataRowJdbcRepository(jdbcTemplate), em, jsonMapper, batchSize);
        CsvInput input = () -> Files.newInputStream(csv);
        // 트랜잭션 시작 전에 TenantContext를 채워야 테넌트 필터가 켜진다 (FR-03)
        return TenantContext.callAs(tenant.getId(), () -> new TransactionTemplate(transactionManager)
                .execute(status -> service.upload(dataset.getId(), input)));
    }

    /** 대여소 형태의 8컬럼 CSV. 타입 판단이 모든 타입을 거치도록 문자열·코드·정수·소수·날짜·불리언을 섞는다. */
    private Path writeCsv(int rows) throws IOException {
        Path file = tempDir.resolve("stations-" + rows + ".csv");
        if (Files.exists(file)) {
            return file;
        }
        LocalDate base = LocalDate.of(2020, 1, 1);
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write("대여소명,station_code,rack_cnt,lat,lng,open_date,in_use,memo\n");
            for (int i = 1; i <= rows; i++) {
                w.write("대여소 " + i + ",ST-" + String.format("%06d", i) + "," + (i % 40) + ","
                        + (37.4 + (i % 1000) / 10000.0) + "," + (126.9 + (i % 1000) / 10000.0) + ","
                        + base.plusDays(i % 2000) + "," + (i % 3 != 0) + ",\"비고 " + i + ", 메모\"\n");
            }
        }
        return file;
    }
}
