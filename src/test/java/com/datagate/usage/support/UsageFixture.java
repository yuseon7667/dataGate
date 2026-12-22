package com.datagate.usage.support;

import com.datagate.openapi.support.OpenApiFixture;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;

/**
 * 사용량 테스트 준비 (FR-10): 실제 API로 가입·공개·신청·승인·발급한 키와 그 ID들.
 * usage_daily는 api_key를 FK로 참조하므로 {@link #cleanUp}에서 usage_daily와 Redis 키를 먼저 지운 뒤 {@link OpenApiFixture#cleanUp}을 부른다.
 */
public class UsageFixture {

    public static final String CSV = "구분,값\nA,1\n";

    private final OpenApiFixture openApi;
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redis;

    public UsageFixture(MockMvc mockMvc, JdbcTemplate jdbcTemplate, StringRedisTemplate redis) {
        this.openApi = new OpenApiFixture(mockMvc, jdbcTemplate);
        this.jdbcTemplate = jdbcTemplate;
        this.redis = redis;
    }

    public OpenApiFixture openApi() {
        return openApi;
    }

    /** 신청 테넌트 {@code applicantCode}가 {@code datasetId}에 받은 키. */
    public IssuedKey issue(String applicantToken, String applicantCode, String ownerToken, Long datasetId) throws Exception {
        openApi.issuedKey(applicantToken, ownerToken, datasetId);
        Long applicationId = jdbcTemplate.queryForObject("""
                SELECT a.id FROM api_application a JOIN tenant t ON t.id = a.applicant_tenant_id
                 WHERE t.code = ? AND a.dataset_id = ?
                """, Long.class, applicantCode, datasetId);
        Long apiKeyId = jdbcTemplate.queryForObject("SELECT id FROM api_key WHERE application_id = ?", Long.class, applicationId);
        return new IssuedKey(applicationId, apiKeyId);
    }

    public Long tenantId(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM tenant WHERE code = ?", Long.class, code);
    }

    public void cleanUp(String... tenantCodes) {
        for (String code : tenantCodes) {
            for (Long keyId : jdbcTemplate.queryForList("""
                    SELECT k.id FROM api_key k JOIN tenant t ON t.id IN (k.owner_tenant_id, k.applicant_tenant_id)
                     WHERE t.code = ?
                    """, Long.class, code)) {
                jdbcTemplate.update("DELETE FROM usage_daily WHERE api_key_id = ?", keyId);
                Set<String> keys = redis.keys("rate:" + keyId + ":*");
                if (!keys.isEmpty()) {
                    redis.delete(keys);
                }
            }
        }
        openApi.cleanUp(tenantCodes);
    }

    public record IssuedKey(Long applicationId, Long apiKeyId) {
    }
}
