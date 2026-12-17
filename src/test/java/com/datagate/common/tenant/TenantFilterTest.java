package com.datagate.common.tenant;

import com.datagate.TestcontainersConfiguration;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.Session;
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
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 테넌트 필터(FR-03)가 어떤 조회에 걸리고 어떤 조회에 걸리지 않는지 실제 MySQL에서 확인한다.
 *
 * <p>@Transactional을 걸지 않는다. 필터는 트랜잭션이 시작될 때 TenantContext를 보고 켜지므로,
 * 테스트 트랜잭션이 먼저 시작되면 실제 요청과 다른 경로를 탄다. 대신 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class TenantFilterTest {

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    EntityManager em;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant tenantA;
    private Tenant tenantB;
    private Dataset datasetA;
    private Dataset datasetB;

    @BeforeEach
    void setUp() {
        tenantA = tenantRepository.save(new Tenant("테넌트A", "filter-a", TenantPlan.FREE));
        tenantB = tenantRepository.save(new Tenant("테넌트B", "filter-b", TenantPlan.FREE));
        datasetA = datasetRepository.save(new Dataset(tenantA, "공통이름"));
        datasetB = datasetRepository.save(new Dataset(tenantB, "공통이름"));
        memberRepository.save(new Member(tenantA, "same@x.io", "hash", MemberRole.OWNER));
        memberRepository.save(new Member(tenantB, "same@x.io", "hash", MemberRole.OWNER));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        for (Tenant t : List.of(tenantA, tenantB)) {
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", t.getId());
        }
    }

    @Test
    @DisplayName("Boot 기본 트랜잭션 매니저 대신 TenantFilterJpaTransactionManager가 쓰인다")
    void usesTenantFilterTransactionManager() {
        assertThat(transactionManager).isInstanceOf(TenantFilterJpaTransactionManager.class);
    }

    @Test
    @DisplayName("TenantContext가 있으면 JPQL·파생 쿼리·findAll·count는 그 테넌트 데이터만 본다")
    void filtersQueries() {
        TenantContext.runAs(tenantA.getId(), () -> {
            assertThat(datasetRepository.findAll()).extracting(Dataset::getId).containsExactly(datasetA.getId());
            assertThat(datasetRepository.count()).isEqualTo(1);
            assertThat(datasetRepository.findVisibleById(datasetA.getId())).isPresent();
            assertThat(datasetRepository.findVisibleById(datasetB.getId())).isEmpty();
            // 직접 조건(tenant B)과 필터(tenant A)가 AND로 붙어 아무것도 안 나온다
            assertThat(datasetRepository.existsByTenantIdAndName(tenantB.getId(), "공통이름")).isFalse();

            assertThat(memberRepository.findAll()).extracting(m -> m.getTenant().getId()).containsExactly(tenantA.getId());
            assertThat(memberRepository.findByTenantIdAndEmail(tenantB.getId(), "same@x.io")).isEmpty();
        });
    }

    @Test
    @DisplayName("TenantContext가 비면 필터가 꺼진다 (가입·로그인 경로)")
    void noContextNoFilter() {
        assertThat(datasetRepository.findAll()).extracting(Dataset::getId)
                .containsExactlyInAnyOrder(datasetA.getId(), datasetB.getId());
        assertThat(memberRepository.findByTenantIdAndEmail(tenantB.getId(), "same@x.io")).isPresent();
    }

    @Test
    @DisplayName("[학습] findById(em.find)에는 필터가 걸리지 않는다 → 테넌트 소유 엔티티 단건 조회에 쓰지 않는다")
    void findByIdIsNotFiltered() {
        TenantContext.runAs(tenantA.getId(), () ->
                assertThat(datasetRepository.findById(datasetB.getId())).isPresent());
    }

    @Test
    @DisplayName("[학습] 네이티브 쿼리와 JdbcTemplate에는 필터가 걸리지 않는다")
    void nativeAndJdbcAreNotFiltered() {
        TenantContext.runAs(tenantA.getId(), () -> {
            Number nativeCount = new TransactionTemplate(transactionManager).execute(status ->
                    (Number) em.createNativeQuery("SELECT COUNT(*) FROM dataset WHERE tenant_id IN (?1, ?2)")
                            .setParameter(1, tenantA.getId()).setParameter(2, tenantB.getId())
                            .getSingleResult());
            assertThat(nativeCount.longValue()).isEqualTo(2);

            Long jdbcCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM dataset WHERE tenant_id IN (?, ?)",
                    Long.class, tenantA.getId(), tenantB.getId());
            assertThat(jdbcCount).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("새 트랜잭션은 시작할 때 TenantContext 값으로 필터를 켠다 (REQUIRES_NEW 포함)")
    void enablesOnBegin() {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        TenantContext.runAs(tenantB.getId(), () -> {
            Long enabledFor = requiresNew.execute(status -> enabledTenantId());
            assertThat(enabledFor).isEqualTo(tenantB.getId());
        });
        Long withoutContext = new TransactionTemplate(transactionManager).execute(status -> enabledTenantId());
        assertThat(withoutContext).isNull();
    }

    @Test
    @DisplayName("TenantContext 없이 시작한 트랜잭션에 참여할 때도 그 시점의 TenantContext에 맞춘다 (테스트 @Transactional 경로)")
    void syncsOnParticipation() {
        new TransactionTemplate(transactionManager).executeWithoutResult(outer -> {
            assertThat(enabledTenantId()).isNull();

            // 서비스 @Transactional이 바깥 트랜잭션에 참여하는 상황. 리포지토리 메서드도 @Transactional이라 같은 경로를 탄다
            TenantContext.runAs(tenantA.getId(), () ->
                    assertThat(datasetRepository.findAll()).extracting(Dataset::getId).containsExactly(datasetA.getId()));

            // TenantContext가 비면 다음 참여 때 다시 꺼진다
            assertThat(datasetRepository.findAll()).hasSize(2);
        });
    }

    /** 현재 트랜잭션 세션에 켜진 테넌트 필터의 tenantId. 꺼져 있으면 null */
    private Long enabledTenantId() {
        var filter = em.unwrap(Session.class).getEnabledFilter(TenantFilters.NAME);
        return filter == null ? null : (Long) filter.getParameterValue(TenantFilters.PARAM);
    }
}
