package com.datagate.export.perf;

import com.datagate.TestcontainersConfiguration;
import com.datagate.dataset.infra.DataRowJdbcRepository;
import com.datagate.dataset.infra.DataRowJdbcRepository.DataRowRecord;
import com.datagate.export.application.ExportFileWriter;
import com.datagate.export.application.ExportProperties;
import com.datagate.export.domain.ExportFormat;
import com.datagate.openapi.domain.RowFilters;
import com.datagate.openapi.infra.DataRowQuery;
import com.datagate.openapi.infra.OpenApiDatasetQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 다운로드 파일 생성의 메모리·시간 측정 (NFR-04). {@code ./gradlew perfTest --tests '*ExportPerfTest.메서드' -PperfHeap=2g} 로만 실행된다.
 *
 * <p>비교 대상은 같은 {@link ExportFileWriter}에서 한 번에 읽는 행 수만 바꾼 것이다. "전체 적재"는 모든 행을 한 번에 읽는다.
 * 로컬 Testcontainers MySQL이라 시간의 절대값보다 조건 간 비교로 본다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Tag("perf")
class ExportPerfTest {

    private static final int ROWS = 500_000;
    private static final int CURRENT_BATCH = 5_000; // application.yml의 datagate.export.batch-size
    private static final int MEMORY_SAMPLES = 10;
    private static final double MB = 1024.0 * 1024.0;
    private static final List<String> COLUMNS = List.of(
            "station_nm", "station_cd", "rack_cnt", "lat", "lng", "open_dt", "in_use", "memo");

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    OpenApiDatasetQuery datasetQuery;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    PlatformTransactionManager transactionManager;

    @TempDir
    Path tempDir;

    private long tenantId;
    private long dataset;

    @BeforeEach
    void loadRows() {
        String code = "perf-exp-" + System.nanoTime() % 1_000_000;
        jdbcTemplate.update("INSERT INTO tenant (name, code, plan, created_at, updated_at) VALUES ('성능 측정', ?, 'FREE', NOW(), NOW())", code);
        tenantId = jdbcTemplate.queryForObject("SELECT id FROM tenant WHERE code = ?", Long.class, code);
        dataset = createDataset(ROWS);
        DataRowJdbcRepository repository = new DataRowJdbcRepository(jdbcTemplate);
        List<DataRowRecord> batch = new ArrayList<>(5_000);
        for (int i = 1; i <= ROWS; i++) {
            batch.add(new DataRowRecord(i, payload(i)));
            if (batch.size() == 5_000) {
                repository.insertBatch(dataset, batch);
                batch.clear();
            }
        }
        repository.insertBatch(dataset, batch);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE r FROM data_row r JOIN dataset d ON d.id = r.dataset_id WHERE d.tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE c FROM dataset_column c JOIN dataset d ON d.id = c.dataset_id WHERE d.tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", tenantId);
    }

    /**
     * A. 살아 있는 힙. 읽은 직후 GC를 실행하고 남은 양을 잰다 (치우지 않은 쓰레기를 빼려고). GC 때문에 느려지므로 시간은 보지 않는다.
     * 쿼리가 끝난 뒤에 재므로 JDBC 드라이버가 결과를 받는 동안의 순간 사용량은 들어가지 않는다. 전체 적재의 실제 최댓값은 이보다 크다.
     */
    @Test
    @DisplayName("A. 메모리: 5,000행씩과 전체 적재, 10만·30만·50만 행")
    void memory() {
        printHeader("A. 살아 있는 힙 (MB)");
        System.out.println("[perf] | 방식 | 행 수 | 시작 전 | 생성 중 최대 | 늘어난 양 |");
        for (int rows : new int[]{100_000, 300_000, ROWS}) {
            long target = rows == ROWS ? dataset : copyDataset(rows);
            for (int batch : new int[]{CURRENT_BATCH, rows + 1}) {
                long before = usedAfterGc();
                HeapSampler sampler = new HeapSampler(Math.max(1, rows / Math.min(batch, rows) / MEMORY_SAMPLES));
                export(target, sampler, batch, ExportFormat.CSV);
                System.out.printf("[perf] | %s | %,d | %.1f | %.1f | %.1f |%n", label(batch, rows), rows,
                        before / MB, sampler.max / MB, (sampler.max - before) / MB);
            }
        }
    }

    /** B. 시간과 파일 크기. 뒤에 실행할수록 예열로 빨라질 수 있어 순방향·역방향으로 한 번씩 잰다. */
    @Test
    @DisplayName("B. 시간: 50만 행, CSV·ZIP, 1,000·5,000·20,000행씩")
    void time() {
        int[] batches = {1_000, CURRENT_BATCH, 20_000};
        for (ExportFormat format : ExportFormat.values()) {
            export(dataset, new DataRowQuery(jdbcTemplate), CURRENT_BATCH, format); // 예열
        }
        printHeader("B. 시간과 파일 크기");
        System.out.println("[perf] | round | 형식 | 한 번에 읽는 행 | ms | 파일 MB |");
        for (int round = 1; round <= 2; round++) {
            for (ExportFormat format : ExportFormat.values()) {
                for (int i = 0; i < batches.length; i++) {
                    int batch = batches[round == 1 ? i : batches.length - 1 - i];
                    Result result = export(dataset, new DataRowQuery(jdbcTemplate), batch, format);
                    System.out.printf("[perf] | %d | %s | %,d | %,d | %.1f |%n", round, format, batch, result.millis, result.bytes / MB);
                }
            }
        }
    }

    /** C. {@code -PperfHeap=256m} 으로 실행한다. 전체 적재는 실패할 수 있어 성공 여부를 assert하지 않고 결과만 출력한다. */
    @Test
    @DisplayName("C. 작은 힙: 50만 행을 끝까지 만드는지")
    void smallHeap() {
        printHeader("C. 작은 힙");
        System.out.println("[perf] | 방식 | 결과 |");
        Result streaming = export(dataset, new DataRowQuery(jdbcTemplate), CURRENT_BATCH, ExportFormat.CSV);
        System.out.printf("[perf] | %s | 완료 %,d ms, %.1f MB |%n", label(CURRENT_BATCH, ROWS), streaming.millis, streaming.bytes / MB);
        assertThat(streaming.bytes).isPositive();

        String outcome;
        try {
            Result all = export(dataset, new DataRowQuery(jdbcTemplate), ROWS + 1, ExportFormat.CSV);
            outcome = String.format("완료 %,d ms", all.millis);
        } catch (Throwable t) { // OutOfMemoryError가 다른 예외에 싸여 올 수도 있다
            Throwable root = t;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            outcome = "실패: " + root;
        }
        System.out.printf("[perf] | %s | %s |%n", label(ROWS + 1, ROWS), outcome);
    }

    // ---------- 도우미 ----------

    /** 운영과 같은 경로. 서비스를 직접 만들어 프록시가 없으므로 같은 조건의 트랜잭션을 여기서 연다. */
    private Result export(long datasetId, DataRowQuery query, int batchSize, ExportFormat format) {
        ExportFileWriter writer = new ExportFileWriter(datasetQuery, query, jsonMapper,
                new ExportProperties(tempDir, batchSize, Duration.ofHours(1), Duration.ofHours(1), 5));
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        Path file = tempDir.resolve("export." + format);
        long start = System.nanoTime();
        transaction.executeWithoutResult(status -> {
            try {
                writer.write(datasetId, format, file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        long millis = (System.nanoTime() - start) / 1_000_000;
        try {
            return new Result(millis, Files.size(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static long usedAfterGc() {
        System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static String label(int batch, int rows) {
        return batch > rows ? "전체 적재" : String.format("%,d행씩", batch);
    }

    private static void printHeader(String title) {
        String gc = ManagementFactory.getGarbageCollectorMXBeans().getFirst().getName();
        System.out.printf("%n[perf] %s, 최대 힙 %.0f MB, GC %s%n", title, Runtime.getRuntime().maxMemory() / MB, gc);
    }

    private long createDataset(int rows) {
        jdbcTemplate.update("INSERT INTO dataset (tenant_id, name, status, row_count, created_at, updated_at) VALUES (?, ?, 'PUBLISHED', ?, NOW(), NOW())",
                tenantId, "rows-" + rows, rows);
        long id = jdbcTemplate.queryForObject("SELECT id FROM dataset WHERE tenant_id = ? AND name = ?", Long.class, tenantId, "rows-" + rows);
        for (int i = 0; i < COLUMNS.size(); i++) {
            jdbcTemplate.update("INSERT INTO dataset_column (dataset_id, source_name, std_name, data_type, ordinal_position, created_at) VALUES (?, ?, ?, 'STRING', ?, NOW())",
                    id, COLUMNS.get(i), COLUMNS.get(i), i + 1);
        }
        return id;
    }

    private long copyDataset(int rows) {
        long id = createDataset(rows);
        jdbcTemplate.update("INSERT INTO data_row (dataset_id, row_no, payload) SELECT ?, row_no, payload FROM data_row WHERE dataset_id = ? AND row_no <= ?",
                id, dataset, rows);
        return id;
    }

    /** FR-04 측정(DatasetUploadPerfSupport)과 같은 대여소 형태의 8컬럼. */
    private String payload(int i) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("station_nm", "대여소 " + i);
        values.put("station_cd", String.format("ST-%06d", i));
        values.put("rack_cnt", String.valueOf(i % 40));
        values.put("lat", String.valueOf(37.4 + (i % 1000) / 10000.0));
        values.put("lng", String.valueOf(126.9 + (i % 1000) / 10000.0));
        values.put("open_dt", LocalDate.of(2020, 1, 1).plusDays(i % 2000).toString());
        values.put("in_use", String.valueOf(i % 3 != 0));
        values.put("memo", "비고 " + i + ", 메모");
        return jsonMapper.writeValueAsString(values);
    }

    private record Result(long millis, long bytes) {
    }

    /** 읽은 행을 들고 있는 순간(find가 돌아가기 직전)에 살아 있는 힙을 잰다. */
    private class HeapSampler extends DataRowQuery {

        private final int every;
        private int calls;
        private long max;

        HeapSampler(int every) {
            super(jdbcTemplate);
            this.every = every;
        }

        @Override
        public List<RawRow> find(long datasetId, long afterRowNo, RowFilters filters, int limit) {
            List<RawRow> rows = super.find(datasetId, afterRowNo, filters, limit);
            if (calls++ % every == 0) {
                max = Math.max(max, usedAfterGc());
                assertThat(rows).isNotNull(); // GC 중에도 rows가 살아 있게 뒤에서 한 번 더 쓴다
            }
            return rows;
        }
    }
}
