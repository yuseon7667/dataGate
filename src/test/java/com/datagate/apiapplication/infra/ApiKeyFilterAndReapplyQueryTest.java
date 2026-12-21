package com.datagate.apiapplication.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apiapplication.application.ApiApplicationService;
import com.datagate.apikey.domain.ApiKey;
import com.datagate.apikey.infra.ApiKeyRepository;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * api_key 테넌트 필터(소유·신청 테넌트만 보임)와 재신청 판단 쿼리({@code countInProgress})의 만료 경계를 실제 MySQL에서 확인한다.
 * @Transactional을 걸지 않는다. 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ApiKeyFilterAndReapplyQueryTest {

    @Autowired
    ApiApplicationService service;

    @Autowired
    ApiApplicationRepository applicationRepository;

    @Autowired
    ApiKeyRepository apiKeyRepository;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant owner;
    private Tenant consumer;
    private Tenant third;
    private Member applicant;
    private Dataset dataset;
    private Long applicationId;
    private LocalDateTime expiresAt;

    @BeforeEach
    void setUp() {
        owner = tenantRepository.save(new Tenant("소유", "kf-owner", TenantPlan.FREE));
        consumer = tenantRepository.save(new Tenant("신청", "kf-consumer", TenantPlan.FREE));
        third = tenantRepository.save(new Tenant("제3", "kf-third", TenantPlan.FREE));
        Member reviewer = memberRepository.save(new Member(owner, "r@o.io", "hash", MemberRole.OWNER));
        applicant = memberRepository.save(new Member(consumer, "a@c.io", "hash", MemberRole.VIEWER));
        Dataset d = new Dataset(owner, "공개");
        d.completeLoad(1);
        d.publish();
        dataset = datasetRepository.save(d);

        applicationId = TenantContext.callAs(consumer.getId(),
                () -> service.apply(dataset.getId(), applicant.getId(), null).getId());
        TenantContext.runAs(owner.getId(), () -> service.approve(applicationId, reviewer.getId()));
        TenantContext.runAs(consumer.getId(), () -> service.issueKey(applicationId, applicant.getId()));
        // DB의 DATETIME은 초 단위라 엔티티 값 대신 저장된 값을 기준으로 경계를 잡는다
        expiresAt = jdbcTemplate.queryForObject(
                "SELECT expires_at FROM api_key WHERE application_id = ?", LocalDateTime.class, applicationId);
    }

    @AfterEach
    void tearDown() {
        for (Tenant t : List.of(owner, consumer, third)) {
            jdbcTemplate.update("DELETE FROM api_key WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
            jdbcTemplate.update("DELETE FROM api_application WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
        }
        for (Tenant t : List.of(owner, consumer, third)) {
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", t.getId());
        }
    }

    @Test
    @DisplayName("api_key 필터: 소유·신청 테넌트는 키를 보고, 제3 테넌트는 못 본다")
    void apiKeyFilter() {
        for (Tenant visible : List.of(owner, consumer)) {
            TenantContext.runAs(visible.getId(), () -> {
                assertThat(apiKeyRepository.findAll()).extracting(ApiKey::getApplicationId).containsExactly(applicationId);
                assertThat(apiKeyRepository.existsByApplicationId(applicationId)).isTrue();
            });
        }
        TenantContext.runAs(third.getId(), () -> {
            assertThat(apiKeyRepository.findAll()).isEmpty();
            assertThat(apiKeyRepository.findByApplicationIdIn(List.of(applicationId))).isEmpty();
            assertThat(apiKeyRepository.existsByApplicationId(applicationId)).isFalse();
        });
    }

    @Test
    @DisplayName("재신청 판단 만료 경계 (DB 비교): 만료 1초 전에는 진행 중(1), 정각부터 진행 중 아님(0). isUsable과 같은 기준")
    void countInProgressExpiryBoundary() {
        TenantContext.runAs(consumer.getId(), () -> {
            assertThat(applicationRepository.countInProgress(dataset.getId(), applicant.getId(), expiresAt.minusSeconds(1)))
                    .isEqualTo(1);
            assertThat(applicationRepository.countInProgress(dataset.getId(), applicant.getId(), expiresAt)).isZero();
            assertThat(applicationRepository.countInProgress(dataset.getId(), applicant.getId(), expiresAt.plusSeconds(1)))
                    .isZero();
        });
    }

    @Test
    @DisplayName("재신청 판단: 키를 아직 안 받은 승인 신청은 진행 중이다")
    void approvedWithoutKeyIsInProgress() {
        jdbcTemplate.update("DELETE FROM api_key WHERE application_id = ?", applicationId);

        TenantContext.runAs(consumer.getId(), () ->
                assertThat(applicationRepository.countInProgress(dataset.getId(), applicant.getId(), expiresAt.plusDays(365)))
                        .isEqualTo(1));
    }
}
