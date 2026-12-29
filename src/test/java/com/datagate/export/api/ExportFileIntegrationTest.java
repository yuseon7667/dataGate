package com.datagate.export.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.export.application.ExportCleanupScheduler;
import com.datagate.export.application.ExportCleanupService;
import com.datagate.export.application.ExportJobQueue;
import com.datagate.export.application.ExportProperties;
import com.datagate.export.application.ExportWorker;
import com.datagate.openapi.support.MutableClock;
import com.datagate.openapi.support.OpenApiFixture;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.util.FileSystemUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 파일 다운로드와 만료 파일 정리 (FR-11 PR B-2). P의 데이터셋에 C와 D가 각각 키를 받는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, ExportFileIntegrationTest.ClockConfig.class})
class ExportFileIntegrationTest {

    private static final String[] TENANTS = {"exp-f-p", "exp-f-c", "exp-f-d"};
    private static final Instant NOW = Instant.parse("2026-12-29T03:00:00Z");
    private static final Duration RETENTION = Duration.ofHours(24);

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
    ExportCleanupService cleanupService;

    @Autowired
    ExportCleanupScheduler cleanupScheduler;

    @Autowired
    ExportProperties properties;

    private OpenApiFixture fixture;
    private String ownerP;
    private Long dataset;
    private String keyC;
    private String keyD;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NOW);
        FileSystemUtils.deleteRecursively(properties.dir());
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        ownerP = fixture.ownerToken("exp-f-p");
        dataset = fixture.publishedDataset(ownerP, "파일 대상", "id,name\n1,가\n2,b\n3,c\n");
        keyC = fixture.issuedKey(fixture.ownerToken("exp-f-c"), ownerP, dataset);
        keyD = fixture.issuedKey(fixture.ownerToken("exp-f-d"), ownerP, dataset);
    }

    @AfterEach
    void tearDown() throws IOException {
        jdbcTemplate.update("""
                DELETE j FROM export_job j JOIN dataset d ON d.id = j.dataset_id JOIN tenant t ON t.id = d.tenant_id
                 WHERE t.code = 'exp-f-p'
                """);
        fixture.cleanUp(TENANTS);
        FileSystemUtils.deleteRecursively(properties.dir());
    }

    // ---------- 다운로드 ----------

    @Test
    @DisplayName("CSV: 만든 파일 그대로, 파일 이름에 데이터셋 버전이 들어간다")
    void downloadsCsv() throws Exception {
        long jobId = completedJob("CSV");
        byte[] expected = Files.readAllBytes(file(jobId + "-1.csv"));

        byte[] body = getFile(keyC, jobId)
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"dataset-" + dataset + "-v1.csv\""))
                .andExpect(header().longValue("Content-Length", expected.length))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(body).isEqualTo(expected);
        assertThat(new String(body, StandardCharsets.UTF_8)).contains("1,가", "2,b", "3,c");
    }

    @Test
    @DisplayName("ZIP: 받은 본문을 풀면 CSV가 나온다")
    void downloadsZip() throws Exception {
        long jobId = completedJob("ZIP");

        byte[] body = getFile(keyC, jobId)
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/zip"))
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"dataset-" + dataset + "-v1.zip\""))
                .andReturn().getResponse().getContentAsByteArray();

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(body))) {
            assertThat(zip.getNextEntry()).isNotNull();
            assertThat(new String(zip.readAllBytes(), StandardCharsets.UTF_8)).contains("1,가", "3,c");
        }
    }

    @Test
    @DisplayName("이어받기: Range로 요청하면 206과 그 부분만 온다")
    void supportsRange() throws Exception {
        long jobId = completedJob("CSV");
        byte[] all = Files.readAllBytes(file(jobId + "-1.csv"));

        byte[] rest = mockMvc.perform(get("/open-api/v1/exports/{id}/file", jobId).header("X-API-Key", keyC).header("Range", "bytes=5-"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 5-" + (all.length - 1) + "/" + all.length))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(rest).isEqualTo(Arrays.copyOfRange(all, 5, all.length));
    }

    @Test
    @DisplayName("다른 키의 작업과 없는 작업은 같은 404")
    void otherKeyIsNotFound() throws Exception {
        long jobId = completedJob("CSV");

        String other = OpenApiFixture.body(getFile(keyD, jobId).andExpect(status().isNotFound()));
        String missing = OpenApiFixture.body(getFile(keyC, 999_999_999L).andExpect(status().isNotFound()));
        assertThat(other).isEqualTo(missing);
    }

    @Test
    @DisplayName("파일을 만든 뒤 데이터셋이 폐기되면 404")
    void deprecatedDatasetIsNotFound() throws Exception {
        long jobId = completedJob("CSV");
        fixture.deprecate(ownerP, dataset);

        getFile(keyC, jobId).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("PENDING·PROCESSING은 409 EXPORT_NOT_READY, FAILED는 409 EXPORT_FAILED")
    void notCompleted() throws Exception {
        long jobId = request("CSV");
        getFile(keyC, jobId).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXPORT_NOT_READY"));

        ExportJobQueue.ClaimedJob claimed = queue.claim().orElseThrow();
        getFile(keyC, jobId).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EXPORT_NOT_READY"));

        queue.fail(claimed, "db-host-1");
        String body = OpenApiFixture.body(getFile(keyC, jobId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EXPORT_FAILED")));
        assertThat(body).doesNotContain("db-host-1");
    }

    @Test
    @DisplayName("Accept: text/csv로 불러도 오류는 JSON으로 온다")
    void errorIsJsonEvenIfClientAcceptsCsv() throws Exception {
        long jobId = request("CSV");

        mockMvc.perform(get("/open-api/v1/exports/{id}/file", jobId).header("X-API-Key", keyC).header("Accept", "text/csv"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("EXPORT_NOT_READY"));
    }

    @Test
    @DisplayName("완료 24시간 직전에는 받을 수 있고 정각부터 410. 정리 작업이 아직 파일을 지우지 않았어도 같다")
    void expiryBoundary() throws Exception {
        long jobId = completedJob("CSV");

        clock.set(NOW.plus(RETENTION).minusSeconds(1));
        getFile(keyC, jobId).andExpect(status().isOk());

        clock.set(NOW.plus(RETENTION));
        assertThat(file(jobId + "-1.csv")).exists();
        getFile(keyC, jobId).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("EXPORT_EXPIRED"));

        cleanupService.deleteExpired();
        getFile(keyC, jobId).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("EXPORT_EXPIRED"));
    }

    @Test
    @DisplayName("보관 기간 안인데 디스크에 파일이 없으면 410이고 경로는 노출하지 않는다")
    void missingFile() throws Exception {
        long jobId = completedJob("CSV");
        Files.delete(file(jobId + "-1.csv"));

        String body = OpenApiFixture.body(getFile(keyC, jobId).andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("EXPORT_EXPIRED")));
        assertThat(body).doesNotContain(jobId + "-1.csv");
    }

    // ---------- 정리 ----------

    @Test
    @DisplayName("만료된 파일만 지우고 file_path를 비운다. 상태는 COMPLETED로 남는다")
    void deletesExpiredOnly() throws Exception {
        long old = completedJob("CSV");
        clock.advance(Duration.ofHours(1));
        long recent = completedJob("ZIP");

        clock.set(NOW.plus(RETENTION).minusSeconds(1));
        assertThat(cleanupService.deleteExpired()).isZero();

        clock.set(NOW.plus(RETENTION));
        assertThat(cleanupService.deleteExpired()).isEqualTo(1);
        assertThat(file(old + "-1.csv")).doesNotExist();
        assertThat(filePath(old)).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM export_job WHERE id = ?", String.class, old)).isEqualTo("COMPLETED");
        assertThat(file(recent + "-1.zip")).exists();
        assertThat(filePath(recent)).isNotNull();
        assertThat(cleanupService.deleteExpired()).isZero();
    }

    @Test
    @DisplayName("파일 하나를 지우지 못해도 나머지는 지우고, 못 지운 것은 다음 차례에 다시 시도한다")
    void retriesFailedDelete() throws Exception {
        long stuck = completedJob("CSV");
        long normal = completedJob("CSV");
        // 비어 있지 않은 폴더로 바꿔 삭제가 실패하게 한다
        Path stuckPath = file(stuck + "-1.csv");
        Files.delete(stuckPath);
        Files.createDirectory(stuckPath);
        Files.createFile(stuckPath.resolve("child"));
        clock.set(NOW.plus(RETENTION));

        assertThat(cleanupService.deleteExpired()).isEqualTo(1);
        assertThat(filePath(stuck)).isNotNull();
        assertThat(filePath(normal)).isNull();

        Files.delete(stuckPath.resolve("child"));
        assertThat(cleanupService.deleteExpired()).isEqualTo(1);
        assertThat(filePath(stuck)).isNull();
    }

    @Test
    @DisplayName("주인 없는 파일: 오래됐고 기록에 없는 worker 파일만 지운다")
    void deletesOrphans() throws Exception {
        long completed = completedJob("CSV"); // {id}-1.csv가 기록돼 있다
        long processing = request("CSV");
        queue.claim();                        // 1번째 시도를 만드는 중
        Path recorded = aged(completed + "-1.csv");
        Path inProgress = aged(processing + "-1.csv");
        Path otherAttempt = aged(completed + "-2.csv");
        Path unknownJob = aged("999999999-1.zip");
        Path otherName = aged("report.csv");
        Path similarName = aged("backup-" + completed + "-2.csv");
        Path recent = Files.createFile(file("999999999-2.zip"));
        Files.setLastModifiedTime(recent, FileTime.from(NOW.minus(RETENTION)));

        assertThat(cleanupService.deleteOrphans()).isEqualTo(2);

        assertThat(otherAttempt).doesNotExist();
        assertThat(unknownJob).doesNotExist();
        assertThat(recorded).exists();
        assertThat(inProgress).exists();
        assertThat(otherName).exists();
        assertThat(similarName).exists();
        assertThat(recent).exists();
    }

    @Test
    @DisplayName("저장 폴더가 아직 없어도 정리 작업은 실패하지 않고, 있으면 만료·주인 없는 파일을 함께 지운다")
    void scheduler() throws Exception {
        assertThat(properties.dir()).doesNotExist();
        cleanupScheduler.run();

        long jobId = completedJob("CSV");
        clock.set(NOW.plus(RETENTION));
        Path orphan = aged("999999999-1.csv");
        cleanupScheduler.run();

        assertThat(file(jobId + "-1.csv")).doesNotExist();
        assertThat(orphan).doesNotExist();
    }

    // ---------- 도우미 ----------

    private int requestNo;

    private long request(String format) throws Exception {
        String response = OpenApiFixture.body(mockMvc.perform(post("/open-api/v1/datasets/{id}/exports", dataset)
                        .header("X-API-Key", keyC).header("Idempotency-Key", "r" + requestNo++)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"" + format + "\"}"))
                .andExpect(status().isAccepted()));
        return ((Number) JsonPath.read(response, "$.jobId")).longValue();
    }

    private long completedJob(String format) throws Exception {
        long jobId = request(format);
        assertThat(worker.processNext()).isTrue();
        return jobId;
    }

    private ResultActions getFile(String key, long jobId) throws Exception {
        return mockMvc.perform(get("/open-api/v1/exports/{id}/file", jobId).header("X-API-Key", key));
    }

    private String filePath(long jobId) {
        return jdbcTemplate.queryForObject("SELECT file_path FROM export_job WHERE id = ?", String.class, jobId);
    }

    private Path file(String name) {
        return properties.dir().resolve(name);
    }

    /** 보관 기간보다 1초 더 오래된 파일. 없으면 만든다. */
    private Path aged(String name) throws IOException {
        Path path = file(name);
        if (!Files.exists(path)) {
            Files.createFile(path);
        }
        Files.setLastModifiedTime(path, FileTime.from(NOW.minus(RETENTION).minusSeconds(1)));
        return path;
    }
}
