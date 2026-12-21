package com.datagate.apiapplication.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.dataset.support.QueryCounter;
import com.datagate.dataset.support.QueryCounter.Counted;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 신청 목록에 키 정보를 붙여도 N+1이 없다 (CLAUDE.md N+1 규칙). 쿼리 = 신청 목록 1 + count 1 + 키 IN 1.
 * @Transactional을 걸지 않는다 (실제 요청처럼 서비스 트랜잭션에서 실행). 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ApiApplicationListQueryCountTest {

    private static final int APPLICATIONS = 5;
    private static final int PAGE_SIZE = 3; // 신청 수보다 작게 해 count 쿼리도 나가게 한다

    @Autowired
    ApiApplicationService service;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant owner;
    private Tenant consumer;

    @BeforeEach
    void setUp() {
        owner = tenantRepository.save(new Tenant("소유", "qc-owner", TenantPlan.FREE));
        consumer = tenantRepository.save(new Tenant("신청", "qc-consumer", TenantPlan.FREE));
        Member reviewer = memberRepository.save(new Member(owner, "r@o.io", "hash", MemberRole.OWNER));
        Dataset d = new Dataset(owner, "공개");
        d.completeLoad(1);
        d.publish();
        Dataset dataset = datasetRepository.save(d);

        // 신청자 5명이 같은 데이터셋에 신청 → 승인 → 키 발급
        for (int i = 0; i < APPLICATIONS; i++) {
            Member applicant = memberRepository.save(new Member(consumer, "a" + i + "@c.io", "hash", MemberRole.VIEWER));
            Long id = TenantContext.callAs(consumer.getId(),
                    () -> service.apply(dataset.getId(), applicant.getId(), null).getId());
            TenantContext.runAs(owner.getId(), () -> service.approve(id, reviewer.getId()));
            TenantContext.runAs(consumer.getId(), () -> service.issueKey(id, applicant.getId()));
        }
    }

    @AfterEach
    void tearDown() {
        for (Tenant t : List.of(owner, consumer)) {
            jdbcTemplate.update("DELETE FROM api_key WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
            jdbcTemplate.update("DELETE FROM api_application WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", t.getId(), t.getId());
        }
        for (Tenant t : List.of(owner, consumer)) {
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", t.getId());
        }
    }

    @Test
    @DisplayName("받은 신청 목록 + 키 요약: 쿼리 3개 (목록·count·키 IN), 페이지의 신청마다 키가 붙는다")
    void receivedListHasNoNPlusOne() {
        QueryCounter counter = new QueryCounter(entityManagerFactory);

        Counted<Page<ApplicationView>> counted = TenantContext.callAs(owner.getId(),
                () -> counter.count(() -> service.listReceived(0, PAGE_SIZE)));

        assertThat(counted.statements()).isEqualTo(3);
        assertThat(counted.result().getContent()).hasSize(PAGE_SIZE)
                .allSatisfy(view -> assertThat(view.apiKey()).isNotNull());
        assertThat(counted.result().getTotalElements()).isEqualTo(APPLICATIONS);
    }
}
