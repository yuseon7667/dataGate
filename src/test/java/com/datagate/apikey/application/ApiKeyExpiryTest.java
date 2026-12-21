package com.datagate.apikey.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apiapplication.application.ApiApplicationService;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 만료 처리(ACTIVE → EXPIRED)와 스케줄러 (FR-07). 실제 MySQL에서 벌크 UPDATE의 경계와 대상을 확인한다.
 *
 * <p>테스트 프로필은 cron이 "-"라 스케줄러가 스스로 돌지 않는다. 만료 처리 메서드에 시각을 넘겨 직접 부른다.
 * @Transactional을 걸지 않는다. 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ApiKeyExpiryTest {

    private static final LocalDateTime T = LocalDateTime.of(2027, 1, 20, 10, 0, 0);

    @Autowired
    ApiKeyService apiKeyService;

    @Autowired
    ApiKeyExpiryScheduler scheduler;

    @Autowired
    ApiApplicationService applicationService;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Value("${datagate.api-key.expire-cron}")
    String cron;

    private final List<Tenant> tenants = new ArrayList<>();

    @BeforeEach
    void setUp() {
        tenants.clear();
    }

    @AfterEach
    void tearDown() {
        for (Tenant t : tenants) {
            jdbcTemplate.update("DELETE FROM api_key WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
            jdbcTemplate.update("DELETE FROM api_application WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
        }
        for (Tenant t : tenants) {
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", t.getId());
        }
    }

    @Test
    @DisplayName("테스트 프로필에서는 스케줄러 cron이 꺼져 있다 (\"-\")")
    void schedulerDisabledInTests() {
        assertThat(cron).isEqualTo("-");
    }

    @Test
    @DisplayName("만료 경계: expires_at = T인 키는 T에 EXPIRED, T+1초인 키는 ACTIVE 그대로 (정각부터 만료)")
    void expiryBoundary() {
        Long atT = issuedKey("b1");
        Long afterT = issuedKey("b2");
        setExpiresAt(atT, T);
        setExpiresAt(afterT, T.plusSeconds(1));

        int expired = apiKeyService.expireOverdue(T);

        assertThat(expired).isEqualTo(1);
        assertThat(status(atT)).isEqualTo("EXPIRED");
        assertThat(status(afterT)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("REVOKED 키는 만료 시각이 지나도 EXPIRED로 바뀌지 않는다 (폐기 이력 보존)")
    void revokedKeyUntouched() {
        Long id = issuedKey("r");
        jdbcTemplate.update("UPDATE api_key SET status = 'REVOKED', revoked_at = ? WHERE application_id = ?", T.minusDays(1), id);
        setExpiresAt(id, T.minusSeconds(1));

        assertThat(apiKeyService.expireOverdue(T)).isZero();
        assertThat(status(id)).isEqualTo("REVOKED");
    }

    @Test
    @DisplayName("여러 테넌트의 키를 한 번에 처리하고, 다시 돌려도 결과가 같다 (두 번째는 0건)")
    void allTenantsAndIdempotent() {
        Long first = issuedKey("m1");
        Long second = issuedKey("m2"); // 다른 소유·신청 테넌트 쌍
        setExpiresAt(first, T.minusHours(1));
        setExpiresAt(second, T.minusDays(1));

        assertThat(apiKeyService.expireOverdue(T)).isEqualTo(2);
        assertThat(status(first)).isEqualTo("EXPIRED");
        assertThat(status(second)).isEqualTo("EXPIRED");
        assertThat(apiKeyService.expireOverdue(T)).isZero();
    }

    @Test
    @DisplayName("TenantContext가 있으면 거부한다 (필터가 켜져 한 테넌트만 처리되는 것을 막음). 키는 그대로")
    void rejectsTenantContext() {
        Long id = issuedKey("c");
        setExpiresAt(id, T.minusSeconds(1));
        Long tenantId = tenants.getFirst().getId();

        assertThatThrownBy(() -> TenantContext.runAs(tenantId, () -> apiKeyService.expireOverdue(T)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(status(id)).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("스케줄러 작업은 현재 시각 기준으로 만료 키를 처리한다")
    void schedulerJobExpiresOverdueKeys() {
        Long overdue = issuedKey("s1");
        Long valid = issuedKey("s2");
        setExpiresAt(overdue, LocalDateTime.now().minusMinutes(1));

        scheduler.expireOverdueKeys();

        assertThat(status(overdue)).isEqualTo("EXPIRED");
        assertThat(status(valid)).isEqualTo("ACTIVE"); // 방금 발급해 30일 남음
    }

    // ---------- helpers ----------

    /** 소유·신청 테넌트 쌍을 새로 만들고 신청 → 승인 → 키 발급까지 한 신청 ID. */
    private Long issuedKey(String suffix) {
        Tenant owner = tenantRepository.save(new Tenant("소유" + suffix, "exp-o-" + suffix, TenantPlan.FREE));
        Tenant consumer = tenantRepository.save(new Tenant("신청" + suffix, "exp-c-" + suffix, TenantPlan.FREE));
        tenants.add(owner);
        tenants.add(consumer);
        Member reviewer = memberRepository.save(new Member(owner, "r@o.io", "hash", MemberRole.OWNER));
        Member applicant = memberRepository.save(new Member(consumer, "a@c.io", "hash", MemberRole.VIEWER));
        Dataset d = new Dataset(owner, "공개");
        d.completeLoad(1);
        d.publish();
        Dataset dataset = datasetRepository.save(d);

        Long id = TenantContext.callAs(consumer.getId(),
                () -> applicationService.apply(dataset.getId(), applicant.getId(), null).getId());
        TenantContext.runAs(owner.getId(), () -> applicationService.approve(id, reviewer.getId()));
        TenantContext.runAs(consumer.getId(), () -> applicationService.issueKey(id, applicant.getId()));
        return id;
    }

    private void setExpiresAt(Long applicationId, LocalDateTime expiresAt) {
        jdbcTemplate.update("UPDATE api_key SET expires_at = ? WHERE application_id = ?", expiresAt, applicationId);
    }

    private String status(Long applicationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM api_key WHERE application_id = ?", String.class, applicationId);
    }
}
