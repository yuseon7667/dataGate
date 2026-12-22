package com.datagate.usage.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.support.QueryCounter;
import com.datagate.openapi.infra.RedisRateLimitCounter;
import com.datagate.openapi.support.OpenApiFixture;
import com.datagate.usage.application.UsageAggregationService;
import com.datagate.usage.application.UsageQueryService;
import com.datagate.usage.domain.UsagePeriod;
import com.datagate.usage.infra.UsageDailyRepository;
import com.datagate.usage.support.UsageFixture;
import com.datagate.usage.support.UsageFixture.IssuedKey;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 사용량 조회 API 통합 테스트 (FR-10): 실제 토큰·보안 체인·테넌트 필터.
 *
 * <p>P가 공개한 데이터셋에 C가 키를 받았다. X는 관계없는 제3 테넌트.
 * 사용량은 실제 카운터 + 집계 배치로 만든다: 11/28 3회, 11/30 5회, 12/02 1회 (11/29·12/01은 호출 없음).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class UsageApiIntegrationTest {

    private static final String CODE_P = "uq-p";
    private static final String CODE_C = "uq-c";
    private static final String CODE_X = "uq-x";
    private static final LocalDate D1128 = LocalDate.of(2026, 11, 28);
    private static final LocalDate D1130 = LocalDate.of(2026, 11, 30);
    private static final LocalDate D1202 = LocalDate.of(2026, 12, 2);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RedisRateLimitCounter counter;

    @Autowired
    UsageAggregationService aggregationService;

    @Autowired
    UsageQueryService queryService;

    @Autowired
    UsageDailyRepository usageDailyRepository;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    private UsageFixture fixture;
    private String ownerP;
    private String tokenC;
    private String tokenX;
    private IssuedKey keyC;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new UsageFixture(mockMvc, jdbcTemplate, redis);
        ownerP = fixture.openApi().ownerToken(CODE_P);
        tokenC = fixture.openApi().ownerToken(CODE_C);
        tokenX = fixture.openApi().ownerToken(CODE_X);
        Long datasetId = fixture.openApi().publishedDataset(ownerP, "사용량", UsageFixture.CSV);
        keyC = fixture.issue(tokenC, CODE_C, ownerP, datasetId);

        record(D1128, 3);
        record(D1130, 5);
        record(D1202, 1);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp(CODE_P, CODE_C, CODE_X);
    }

    private void record(LocalDate date, int calls) {
        for (int i = 0; i < calls; i++) {
            counter.incrementIfBelow(keyC.apiKeyId(), date, 1000);
        }
        aggregationService.aggregate(date);
    }

    private ResultActions usage(String token, Long applicationId, String from, String to) throws Exception {
        var request = get("/api/applications/{id}/api-key/usage", applicationId);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        return mockMvc.perform(request);
    }

    @Test
    @DisplayName("신청 테넌트: 기간 안의 집계된 날만 날짜 오름차순 (호출 없는 11/29·12/01은 없음, 기간 밖 12/02 제외)")
    void applicantSeesOwnUsage() throws Exception {
        usage(tokenC, keyC.applicationId(), "2026-11-28", "2026-12-01")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicationId").value(keyC.applicationId()))
                .andExpect(jsonPath("$.from").value("2026-11-28"))
                .andExpect(jsonPath("$.to").value("2026-12-01"))
                .andExpect(jsonPath("$.days.length()").value(2))
                .andExpect(jsonPath("$.days[0].usageDate").value("2026-11-28"))
                .andExpect(jsonPath("$.days[0].callCount").value(3))
                .andExpect(jsonPath("$.days[1].usageDate").value("2026-11-30"))
                .andExpect(jsonPath("$.days[1].callCount").value(5));
    }

    @Test
    @DisplayName("소유 테넌트(데이터 제공)도 같은 값을 본다. 경계일 from = to = 12/02 포함")
    void ownerSeesUsage() throws Exception {
        usage(ownerP, keyC.applicationId(), "2026-11-28", "2026-12-02")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days.length()").value(3))
                .andExpect(jsonPath("$.days[2].callCount").value(1));

        usage(ownerP, keyC.applicationId(), "2026-12-02", "2026-12-02")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days.length()").value(1))
                .andExpect(jsonPath("$.days[0].usageDate").value("2026-12-02"));
    }

    @Test
    @DisplayName("제3 테넌트는 404이고 응답 본문이 없는 신청 ID와 같다 (존재를 숨김)")
    void thirdTenantGets404LikeNonexistent() throws Exception {
        String other = OpenApiFixture.body(usage(tokenX, keyC.applicationId(), "2026-11-28", "2026-12-01")
                .andExpect(status().isNotFound()));
        String missing = OpenApiFixture.body(usage(tokenX, 999_999_999L, "2026-11-28", "2026-12-01")
                .andExpect(status().isNotFound()));

        assertThat(other).isEqualTo(missing);
        assertThat((String) JsonPath.read(other, "$.code")).isEqualTo("NOT_FOUND");
    }

    @Test
    @DisplayName("승인됐지만 키를 아직 안 받은 신청은 404 (같은 본문)")
    void approvedWithoutKeyGets404() throws Exception {
        Long dataset2 = fixture.openApi().publishedDataset(ownerP, "사용량2", UsageFixture.CSV);
        String applied = OpenApiFixture.body(mockMvc.perform(post("/api/catalog/datasets/{id}/applications", dataset2)
                        .header("Authorization", "Bearer " + tokenC).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated()));
        Long applicationId = ((Number) JsonPath.read(applied, "$.applicationId")).longValue();
        mockMvc.perform(post("/api/applications/{id}/approve", applicationId).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        String noKey = OpenApiFixture.body(usage(tokenC, applicationId, "2026-11-28", "2026-12-01")
                .andExpect(status().isNotFound()));
        String missing = OpenApiFixture.body(usage(tokenC, 999_999_999L, "2026-11-28", "2026-12-01")
                .andExpect(status().isNotFound()));
        assertThat(noKey).isEqualTo(missing);
    }

    @ParameterizedTest(name = "from={0}, to={1}")
    @CsvSource(value = {
            "NULL, 2026-12-01",
            "2026-11-28, NULL",
            "2026/11/28, 2026-12-01",
            "2026-12-01, 2026-11-28",
            "2026-11-01, 2026-12-02",
    }, nullValues = "NULL")
    @DisplayName("기간 누락·형식 오류·from > to·32일은 400 INVALID_INPUT")
    void invalidPeriod(String from, String to) throws Exception {
        usage(tokenC, keyC.applicationId(), from, to)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    @DisplayName("31일(11/02~12/02)은 200")
    void maxRangeAllowed() throws Exception {
        usage(tokenC, keyC.applicationId(), "2026-11-02", "2026-12-02")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days.length()").value(3));
    }

    @Test
    @DisplayName("토큰 없으면 401")
    void unauthenticated() throws Exception {
        usage(null, keyC.applicationId(), "2026-11-28", "2026-12-01").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("usage_daily 자체에 테넌트 필터가 걸린다: 제3 테넌트 컨텍스트에서 키 ID로 직접 찾아도 0건, 신청 테넌트는 3건")
    void usageDailyIsFiltered() {
        Long tenantX = fixture.tenantId(CODE_X);
        Long tenantC = fixture.tenantId(CODE_C);

        assertThat(TenantContext.callAs(tenantX, () -> usageDailyRepository
                .findByApiKeyIdAndUsageDateBetweenOrderByUsageDateAsc(keyC.apiKeyId(), D1128, D1202))).isEmpty();
        assertThat(TenantContext.callAs(tenantC, () -> usageDailyRepository
                .findByApiKeyIdAndUsageDateBetweenOrderByUsageDateAsc(keyC.apiKeyId(), D1128, D1202))).hasSize(3);
    }

    @Test
    @DisplayName("조회 쿼리 수는 행 수와 상관없이 2개 (키 ID 1 + 사용량 1)")
    void queryCount() {
        Long tenantC = fixture.tenantId(CODE_C);
        QueryCounter queryCounter = new QueryCounter(entityManagerFactory);

        var counted = queryCounter.count(() -> TenantContext.callAs(tenantC,
                () -> queryService.daily(keyC.applicationId(), new UsagePeriod(D1128, D1202))));

        assertThat(counted.result().days()).hasSize(3);
        assertThat(counted.statements()).isEqualTo(2);
    }
}
