package com.datagate.apiapplication.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManager;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [학습] api_application의 두 컬럼 테넌트 필터가 Hibernate 7.4 + MySQL에서 의도대로 동작하는지 확인한다 (FR-06 계획 1단계).
 *
 * <ul>
 *   <li>L1: 조건 {@code :tenantId in (owner_tenant_id, applicant_tenant_id)}가 렌더링·바인딩되어 소유·신청 테넌트만 본다</li>
 *   <li>L2: 같은 필터 이름(tenantFilter)을 엔티티마다 다른 조건으로 달아도 각자 조건이 적용된다</li>
 *   <li>L3: JPQL에서 ApiApplication과 Dataset을 join하면 Dataset 필터도 join 대상에 걸리는가</li>
 * </ul>
 *
 * <p>@Transactional을 걸지 않는다 (TenantFilterTest와 같은 이유). 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ApiApplicationFilterLearningTest {

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    ApiApplicationRepository applicationRepository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    EntityManager em;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant owner;
    private Tenant applicantTenant;
    private Tenant third;
    private Dataset dataset;
    private ApiApplication application;

    @BeforeEach
    void setUp() {
        owner = tenantRepository.save(new Tenant("소유", "learn-owner", TenantPlan.FREE));
        applicantTenant = tenantRepository.save(new Tenant("신청", "learn-applicant", TenantPlan.FREE));
        third = tenantRepository.save(new Tenant("제3", "learn-third", TenantPlan.FREE));
        dataset = datasetRepository.save(new Dataset(owner, "공개데이터"));
        Member applicant = memberRepository.save(new Member(applicantTenant, "a@x.io", "hash", MemberRole.VIEWER));
        application = applicationRepository.save(
                new ApiApplication(dataset.getId(), owner.getId(), applicant.getId(), applicantTenant.getId(), "분석용"));
    }

    @AfterEach
    void tearDown() {
        for (Tenant t : List.of(owner, applicantTenant, third)) {
            jdbcTemplate.update("DELETE FROM api_key WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
            jdbcTemplate.update("DELETE FROM api_application WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
        }
        for (Tenant t : List.of(owner, applicantTenant, third)) {
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", t.getId());
        }
    }

    @Test
    @DisplayName("L1: 소유 테넌트와 신청 테넌트는 신청을 보고, 제3 테넌트는 못 본다")
    void ownerAndApplicantSeeThirdDoesNot() {
        for (Tenant visible : List.of(owner, applicantTenant)) {
            TenantContext.runAs(visible.getId(), () -> {
                assertThat(applicationRepository.findVisibleById(application.getId())).isPresent();
                assertThat(applicationRepository.findAll()).extracting(ApiApplication::getId)
                        .containsExactly(application.getId());
                assertThat(applicationRepository.count()).isEqualTo(1);
            });
        }
        TenantContext.runAs(third.getId(), () -> {
            assertThat(applicationRepository.findVisibleById(application.getId())).isEmpty();
            assertThat(applicationRepository.findAll()).isEmpty();
            assertThat(applicationRepository.count()).isZero();
            // 직접 조건이 맞아도 필터가 AND로 붙어 안 보인다
            assertThat(applicationRepository.findByOwnerTenantId(owner.getId(), org.springframework.data.domain.Pageable.unpaged()))
                    .isEmpty();
        });
    }

    @Test
    @DisplayName("L2: 같은 필터 이름이라도 Dataset은 tenant_id 조건 그대로다 (신청 테넌트에는 소유 테넌트 데이터셋이 안 보인다)")
    void sameFilterNameKeepsPerEntityCondition() {
        TenantContext.runAs(applicantTenant.getId(), () -> {
            assertThat(applicationRepository.findVisibleById(application.getId())).isPresent();
            assertThat(datasetRepository.findVisibleById(dataset.getId())).isEmpty();
        });
        TenantContext.runAs(owner.getId(), () ->
                assertThat(datasetRepository.findVisibleById(dataset.getId())).isPresent());
    }

    @Test
    @DisplayName("L3: [학습] JPQL로 Dataset을 join하면 Dataset 필터가 join 대상에도 걸린다 → 신청 테넌트는 데이터셋 이름을 join으로 못 가져온다")
    void joinedDatasetIsFiltered() {
        String jpql = "select a.id, d.name from ApiApplication a join Dataset d on d.id = a.datasetId where a.id = :id";
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        List<?> asApplicant = TenantContext.callAs(applicantTenant.getId(), () -> tx.execute(s ->
                em.createQuery(jpql).setParameter("id", application.getId()).getResultList()));
        List<?> asOwner = TenantContext.callAs(owner.getId(), () -> tx.execute(s ->
                em.createQuery(jpql).setParameter("id", application.getId()).getResultList()));

        assertThat(asApplicant).isEmpty();
        assertThat(asOwner).hasSize(1);
    }
}
