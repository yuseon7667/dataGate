package com.datagate.export.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.export.application.ExportJobQueue.ClaimedJob;
import com.datagate.export.domain.ExportFormat;
import com.datagate.openapi.infra.DataRowQuery;
import com.datagate.openapi.support.MutableClock;
import com.datagate.openapi.support.OpenApiFixture;
import com.jayway.jsonpath.JsonPath;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 다운로드 worker (FR-11 PR B-1): 파일 내용, 재시도, 멈춘 작업 다시 잡기, 여러 worker의 동시 실행.
 * 테스트 설정은 2행씩 읽는다 (batch-size: 2). 각 worker가 커밋해야 하므로 @Transactional을 걸지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, ExportWorkerIntegrationTest.ClockConfig.class})
class ExportWorkerIntegrationTest {

    private static final String[] TENANTS = {"exp-w-p", "exp-w-c"};
    private static final Instant NOW = Instant.parse("2026-12-29T03:00:00Z");
    private static final Duration TIMEOUT = Duration.ofMinutes(10);

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW, ZoneId.of("Asia/Seoul"));
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MutableClock clock;

    @Autowired
    ExportJobQueue queue;

    @Autowired
    ExportWorker worker;

    @Autowired
    ExportScheduler scheduler;

    @Autowired
    ExportProperties properties;

    @Autowired
    ThreadPoolTaskScheduler taskScheduler;

    @MockitoSpyBean
    DataRowQuery dataRowQuery;

    private OpenApiFixture fixture;
    private String owner;
    private Long dataset;
    private String apiKey;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NOW);
        deleteFiles();
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        owner = fixture.ownerToken("exp-w-p");
        dataset = fixture.publishedDataset(owner, "worker 대상", "id,name\n1,a\n2,b\n3,c\n");
        apiKey = fixture.issuedKey(fixture.ownerToken("exp-w-c"), owner, dataset);
    }

    @AfterEach
    void tearDown() throws IOException {
        jdbcTemplate.update("""
                DELETE j FROM export_job j JOIN dataset d ON d.id = j.dataset_id JOIN tenant t ON t.id = d.tenant_id
                 WHERE t.code = 'exp-w-p'
                """);
        fixture.cleanUp(TENANTS);
        deleteFiles();
    }

    // ---------- 파일 내용 ----------

    @Test
    @DisplayName("CSV: 헤더는 std_name, 값은 쉼표·따옴표·줄바꿈·한글·빈 칸·수식 모양까지 원본 그대로, BOM 없음")
    void writesCsv() throws Exception {
        fixture.upload(owner, dataset, "z,a\n\"x,1\",\"say \"\"hi\"\"\"\n\"줄\n바꿈\",\n=1+1,한글\n");
        long jobId = request("r1", "CSV");

        assertThat(worker.processNext()).isTrue();

        Map<String, Object> job = job(jobId);
        assertThat(job).containsEntry("status", "COMPLETED").containsEntry("dataset_version", 2)
                .containsEntry("file_path", jobId + "-1.csv").containsEntry("attempt_count", 1);
        LocalDateTime completedAt = LocalDateTime.ofInstant(NOW, clock.getZone());
        assertThat(job).containsEntry("completed_at", completedAt).containsEntry("expires_at", completedAt.plusHours(24));

        byte[] bytes = Files.readAllBytes(file(jobId + "-1.csv"));
        assertThat(bytes[0]).isNotEqualTo((byte) 0xEF);
        assertThat(parse(new String(bytes, StandardCharsets.UTF_8))).containsExactly(
                fixture.stdNames(dataset),
                List.of("x,1", "say \"hi\""),
                List.of("줄\n바꿈", ""),
                List.of("=1+1", "한글"));
    }

    @Test
    @DisplayName("ZIP: CSV 하나가 들어 있고 내용이 같다")
    void writesZip() throws Exception {
        long jobId = request("r1", "ZIP");
        worker.processNext();

        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(file(jobId + "-1.zip")), StandardCharsets.UTF_8)) {
            assertThat(zip.getNextEntry().getName()).isEqualTo("dataset-" + dataset + ".csv");
            assertThat(parse(new String(zip.readAllBytes(), StandardCharsets.UTF_8))).containsExactly(
                    fixture.stdNames(dataset), List.of("1", "a"), List.of("2", "b"), List.of("3", "c"));
            assertThat(zip.getNextEntry()).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5})
    @DisplayName("묶음(2행) 경계에서 행이 빠지거나 겹치지 않는다")
    void batchBoundary(int rowCount) throws Exception {
        StringBuilder csv = new StringBuilder("id,name\n");
        List<List<String>> expected = new ArrayList<>();
        for (int i = 1; i <= rowCount; i++) {
            csv.append(i).append(",n").append(i).append('\n');
            expected.add(List.of(String.valueOf(i), "n" + i));
        }
        fixture.upload(owner, dataset, csv.toString());
        long jobId = request("r1", "CSV");
        worker.processNext();

        List<List<String>> records = parse(Files.readString(file(jobId + "-1.csv")));
        assertThat(records.subList(1, records.size())).isEqualTo(expected);
    }

    @Test
    @DisplayName("파일을 만드는 도중 재업로드가 커밋돼도 파일에는 처음 버전만 담기고 그 버전이 기록된다")
    void reuploadDuringExport() throws Exception {
        long jobId = request("r1", "CSV");
        doAnswer(call -> {
            Object firstBatch = call.callRealMethod();
            CompletableFuture.runAsync(() -> {
                try {
                    fixture.upload(owner, dataset, "id,name\n1,new\n2,new\n3,new\n4,new\n");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).orTimeout(20, TimeUnit.SECONDS).join();
            return firstBatch;
        }).when(dataRowQuery).find(anyLong(), eq(0L), any(), anyInt());

        worker.processNext();

        assertThat(jdbcTemplate.queryForObject("SELECT dataset_version FROM dataset WHERE id = ?", Integer.class, dataset)).isEqualTo(2);
        assertThat(job(jobId)).containsEntry("status", "COMPLETED").containsEntry("dataset_version", 1);
        assertThat(Files.readString(file(jobId + "-1.csv"))).contains("1,a", "2,b", "3,c").doesNotContain("new");
    }

    // ---------- 실패와 재시도 ----------

    @Test
    @DisplayName("도중에 실패하면 쓰다 만 파일을 지우고 다시 대기한다. 다음 시도에서 완료된다")
    void retriesAfterFailure() throws Exception {
        long jobId = request("r1", "CSV");
        doThrow(new QueryTimeoutException("db down")).doCallRealMethod()
                .when(dataRowQuery).find(anyLong(), eq(2L), any(), anyInt());

        assertThat(worker.processNext()).isFalse();
        assertThat(job(jobId)).containsEntry("status", "PENDING").containsEntry("attempt_count", 1);
        assertThat((String) job(jobId).get("error_message")).contains("db down");
        assertThat(files()).isEmpty();

        assertThat(worker.processNext()).isTrue();
        assertThat(job(jobId)).containsEntry("status", "COMPLETED").containsEntry("attempt_count", 2)
                .containsEntry("error_message", null);
        assertThat(files()).containsExactly(jobId + "-2.csv");
    }

    @Test
    @DisplayName("3번 모두 실패하면 FAILED이고 더 이상 잡히지 않는다")
    void failsAfterMaxAttempts() throws Exception {
        long jobId = request("r1", "CSV");
        doThrow(new QueryTimeoutException("db down")).when(dataRowQuery).find(anyLong(), anyLong(), any(), anyInt());

        for (int i = 0; i < 3; i++) {
            assertThat(worker.processNext()).isFalse();
        }

        assertThat(job(jobId)).containsEntry("status", "FAILED").containsEntry("attempt_count", 3);
        assertThat(queue.claim()).isEmpty();
        assertThat(files()).isEmpty();
    }

    @Test
    @DisplayName("파일의 행 수가 데이터셋 행 수와 다르면 완료하지 않는다")
    void rowCountMismatch() throws Exception {
        long jobId = request("r1", "CSV");
        jdbcTemplate.update("DELETE FROM data_row WHERE dataset_id = ? AND row_no = 3", dataset);

        worker.processNext();

        assertThat(job(jobId)).containsEntry("status", "PENDING");
        assertThat(files()).isEmpty();
    }

    @Test
    @DisplayName("요청 뒤 데이터셋이 폐기되면 재시도 없이 FAILED")
    void deprecatedDataset() throws Exception {
        long jobId = request("r1", "CSV");
        fixture.deprecate(owner, dataset);

        assertThat(worker.processNext()).isTrue();

        assertThat(job(jobId)).containsEntry("status", "FAILED").containsEntry("attempt_count", 1);
        assertThat(files()).isEmpty();
    }

    // ---------- 멈춘 작업 ----------

    @Test
    @DisplayName("PROCESSING이 정확히 10분이면 그대로 두고, 10분을 넘으면 다시 대기시킨다")
    void recoversStaleJob() throws Exception {
        long jobId = request("r1", "CSV");
        queue.claim();

        clock.advance(TIMEOUT);
        assertThat(queue.recoverStale()).isFalse();
        assertThat(job(jobId)).containsEntry("status", "PROCESSING");

        clock.advance(Duration.ofSeconds(1));
        assertThat(queue.recoverStale()).isTrue();
        assertThat(job(jobId)).containsEntry("status", "PENDING");
        assertThat(queue.recoverStale()).isFalse();
    }

    @Test
    @DisplayName("3번째 시도도 멈추면 FAILED")
    void staleThirdAttemptFails() throws Exception {
        long jobId = request("r1", "CSV");
        for (int i = 0; i < 3; i++) {
            assertThat(queue.claim()).isPresent();
            clock.advance(TIMEOUT.plusSeconds(1));
            assertThat(queue.recoverStale()).isTrue();
        }

        assertThat(job(jobId)).containsEntry("status", "FAILED").containsEntry("attempt_count", 3);
    }

    @Test
    @DisplayName("다른 worker가 다시 잡은 뒤 늦게 끝난 쪽의 완료·실패는 기록되지 않는다")
    void lateResultIsIgnored() throws Exception {
        long jobId = request("r1", "CSV");
        ClaimedJob late = queue.claim().orElseThrow();
        clock.advance(TIMEOUT.plusSeconds(1));
        queue.recoverStale();
        ClaimedJob current = queue.claim().orElseThrow();

        assertThat(queue.complete(late, 9, late.fileName())).isFalse();
        assertThat(queue.failAttempt(late, "late")).isFalse();
        assertThat(queue.fail(late, "late")).isFalse();
        assertThat(job(jobId)).containsEntry("status", "PROCESSING").containsEntry("attempt_count", 2);

        assertThat(queue.complete(current, 1, current.fileName())).isTrue();
        assertThat(job(jobId)).containsEntry("file_path", jobId + "-2.csv");
    }

    @Test
    @DisplayName("파일을 만드는 동안 다른 worker가 다시 잡으면 늦게 끝난 쪽은 자기 파일만 지운다")
    void lateWorkerDeletesOwnFile() throws Exception {
        long jobId = request("r1", "CSV");
        doAnswer(call -> {
            clock.advance(TIMEOUT.plusSeconds(1));
            // 읽기 전용 트랜잭션이 열린 스레드가 아니라 다른 worker 스레드에서 다시 잡는다
            CompletableFuture.runAsync(() -> {
                queue.recoverStale();
                queue.claim();
            }).orTimeout(20, TimeUnit.SECONDS).join();
            return call.callRealMethod();
        }).when(dataRowQuery).find(anyLong(), eq(0L), any(), anyInt());

        worker.processNext();

        assertThat(job(jobId)).containsEntry("status", "PROCESSING").containsEntry("attempt_count", 2);
        assertThat(files()).isEmpty();
    }

    // ---------- 큐와 스케줄러 ----------

    @Test
    @DisplayName("worker 8개가 동시에 잡아도 작업 5개는 한 번씩만 잡힌다")
    void concurrentClaims() throws Exception {
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            jobIds.add(request("r" + i, "CSV"));
        }
        int workers = 8;
        CyclicBarrier barrier = new CyclicBarrier(workers);
        List<Long> claimed = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(workers)) {
            List<Future<Optional<ClaimedJob>>> futures = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return queue.claim();
                }));
            }
            for (Future<Optional<ClaimedJob>> future : futures) {
                future.get(20, TimeUnit.SECONDS).ifPresent(job -> claimed.add(job.jobId()));
            }
        }

        // SKIP LOCKED라 아주 드물게 덜 잡을 수는 있어도 같은 작업을 두 번 잡지는 않는다. 남은 것은 다음 차례에 잡힌다
        for (Optional<ClaimedJob> rest = queue.claim(); rest.isPresent(); rest = queue.claim()) {
            claimed.add(rest.get().jobId());
        }
        assertThat(claimed).containsExactlyInAnyOrderElementsOf(jobIds);
    }

    @Test
    @DisplayName("스케줄러 한 번에 멈춘 작업과 대기 작업을 모두 처리한다")
    void schedulerDrainsQueue() throws Exception {
        long stale = request("r1", "CSV");
        queue.claim();
        clock.advance(TIMEOUT.plusSeconds(1));
        long waiting = request("r2", "ZIP");

        scheduler.run();

        assertThat(job(stale)).containsEntry("status", "COMPLETED").containsEntry("attempt_count", 2);
        assertThat(job(waiting)).containsEntry("status", "COMPLETED").containsEntry("file_format", ExportFormat.ZIP.name());
    }

    @Test
    @DisplayName("스케줄러 스레드는 4개다 (긴 다운로드가 다른 예약 작업을 막지 않게)")
    void schedulerPoolSize() {
        assertThat(taskScheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(4);
    }

    // ---------- 도우미 ----------

    private long request(String idempotencyKey, String format) throws Exception {
        String response = OpenApiFixture.body(mockMvc.perform(post("/open-api/v1/datasets/{id}/exports", dataset)
                        .header("X-API-Key", apiKey).header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"" + format + "\"}"))
                .andExpect(status().isAccepted()));
        return ((Number) JsonPath.read(response, "$.jobId")).longValue();
    }

    private Map<String, Object> job(long jobId) {
        return jdbcTemplate.queryForMap("SELECT * FROM export_job WHERE id = ?", jobId);
    }

    private static List<List<String>> parse(String csv) throws IOException {
        try (CSVParser parser = CSVParser.parse(csv, CSVFormat.DEFAULT)) {
            return parser.stream().map(record -> record.stream().toList()).toList();
        }
    }

    private Path file(String name) {
        return properties.dir().resolve(name);
    }

    private List<String> files() throws IOException {
        if (!Files.exists(properties.dir())) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(properties.dir())) {
            return files.map(path -> path.getFileName().toString()).toList();
        }
    }

    private void deleteFiles() throws IOException {
        for (String name : files()) {
            Files.delete(file(name));
        }
    }
}
