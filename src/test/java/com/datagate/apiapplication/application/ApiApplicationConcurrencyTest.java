package com.datagate.apiapplication.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.apiapplication.domain.ApplicationStatus;
import com.datagate.apiapplication.infra.ApiApplicationRepository;
import com.datagate.common.error.BusinessException;
import com.datagate.common.error.InvalidStateException;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 동시 승인(낙관적 락)과 동시 신청(데이터셋 행 잠금) (FR-06 완료 기준: 중복 승인 차단).
 *
 * <p>@Transactional을 걸지 않는다. 스레드마다 자기 트랜잭션을 커밋해야 경쟁이 생긴다. 끝나면 직접 지운다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ApiApplicationConcurrencyTest {

    private static final int APPLY_THREADS = 8;

    @Autowired
    ApiApplicationService service;

    @Autowired
    ApiApplicationRepository applicationRepository;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant owner;
    private Tenant consumer;
    private Member reviewer1;
    private Member reviewer2;
    private Member applicant;
    private Dataset dataset;
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        owner = tenantRepository.save(new Tenant("소유", "conc-owner", TenantPlan.FREE));
        consumer = tenantRepository.save(new Tenant("신청", "conc-consumer", TenantPlan.FREE));
        reviewer1 = memberRepository.save(new Member(owner, "r1@o.io", "hash", MemberRole.OWNER));
        reviewer2 = memberRepository.save(new Member(owner, "r2@o.io", "hash", MemberRole.ADMIN));
        applicant = memberRepository.save(new Member(consumer, "a@c.io", "hash", MemberRole.VIEWER));
        Dataset d = new Dataset(owner, "공개");
        d.completeLoad(1);
        d.publish();
        dataset = datasetRepository.save(d);
        executor = Executors.newFixedThreadPool(APPLY_THREADS);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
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
    @DisplayName("[@Version] 두 트랜잭션이 같은 REQUESTED를 읽고 둘 다 승인하면, 늦게 커밋한 쪽이 낙관적 락 예외로 실패한다")
    void versionBlocksSecondCommit() throws Exception {
        Long id = newApplication();
        CyclicBarrier bothRead = new CyclicBarrier(2);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        List<Future<Void>> results = new ArrayList<>();
        for (Member reviewer : List.of(reviewer1, reviewer2)) {
            results.add(executor.submit(() -> TenantContext.callAs(owner.getId(), () -> tx.execute(status -> {
                ApiApplication app = applicationRepository.findVisibleById(id).orElseThrow();
                await(bothRead); // 둘 다 REQUESTED(lock_version 0)를 읽은 뒤에 승인한다
                app.approve(reviewer.getId(), LocalDateTime.now());
                return null;
            }))));
        }

        List<Throwable> failures = failuresOf(results);
        assertThat(failures).hasSize(1);
        assertThat(failures.getFirst()).isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(lockVersion(id)).isEqualTo(1L);
    }

    @Test
    @DisplayName("동시 승인(서비스, 스레드 2개): 하나만 성공하고 나머지는 409(낙관적 락 또는 이미 처리됨). 최종 APPROVED, lock_version 1")
    void concurrentApproveOnlyOneWins() throws Exception {
        Long id = newApplication();
        CountDownLatch start = new CountDownLatch(1);

        List<Future<Void>> results = new ArrayList<>();
        for (Member reviewer : List.of(reviewer1, reviewer2)) {
            results.add(executor.submit(() -> {
                start.await();
                TenantContext.runAs(owner.getId(), () -> service.approve(id, reviewer.getId()));
                return null;
            }));
        }
        start.countDown();

        List<Throwable> failures = failuresOf(results);
        assertThat(failures).hasSize(1);
        // 둘 다 같은 버전을 읽으면 낙관적 락, 먼저 커밋된 뒤 읽으면 상태 검사에서 막힌다. 둘 다 409로 응답된다
        assertThat(failures.getFirst()).isInstanceOfAny(OptimisticLockingFailureException.class, InvalidStateException.class);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM api_application WHERE id = ?", String.class, id))
                .isEqualTo(ApplicationStatus.APPROVED.name());
        assertThat(lockVersion(id)).isEqualTo(1L);
    }

    @Test
    @DisplayName("동시 신청(같은 회원, 스레드 8개): REQUESTED는 1건만 생기고 나머지는 409 APPLICATION_IN_PROGRESS")
    void concurrentApplyCreatesOnlyOne() throws Exception {
        CountDownLatch start = new CountDownLatch(1);

        List<Future<Void>> results = new ArrayList<>();
        for (int i = 0; i < APPLY_THREADS; i++) {
            results.add(executor.submit(() -> {
                start.await();
                TenantContext.runAs(consumer.getId(), () -> service.apply(dataset.getId(), applicant.getId(), null));
                return null;
            }));
        }
        start.countDown();

        List<Throwable> failures = failuresOf(results);
        assertThat(failures).hasSize(APPLY_THREADS - 1);
        assertThat(failures).allSatisfy(e -> {
            assertThat(e).isInstanceOf(BusinessException.class);
            assertThat(((BusinessException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(((BusinessException) e).getCode()).isEqualTo("APPLICATION_IN_PROGRESS");
        });
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_application WHERE dataset_id = ? AND applicant_id = ?",
                Long.class, dataset.getId(), applicant.getId())).isEqualTo(1L);
    }

    @Test
    @DisplayName("동시 발급(같은 신청, 스레드 2개): 키는 1개만 생기고 나머지는 409 (사전 확인 또는 application_id UNIQUE)")
    void concurrentIssueCreatesOnlyOneKey() throws Exception {
        Long id = newApplication();
        TenantContext.runAs(owner.getId(), () -> service.approve(id, reviewer1.getId()));
        CountDownLatch start = new CountDownLatch(1);

        List<Future<Void>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            results.add(executor.submit(() -> {
                start.await();
                TenantContext.runAs(consumer.getId(), () -> service.issueKey(id, applicant.getId()));
                return null;
            }));
        }
        start.countDown();

        List<Throwable> failures = failuresOf(results);
        assertThat(failures).hasSize(1);
        // 둘 다 사전 확인을 통과하면 UNIQUE 위반, 한쪽이 먼저 커밋했으면 사전 확인에서 막힌다. 둘 다 409로 응답된다
        assertThat(failures.getFirst()).satisfiesAnyOf(
                e -> assertThat(e).isInstanceOf(DataIntegrityViolationException.class),
                e -> assertThat(e).isInstanceOf(BusinessException.class)
                        .extracting(b -> ((BusinessException) b).getCode()).isEqualTo("API_KEY_ALREADY_ISSUED"));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_key WHERE application_id = ?", Long.class, id))
                .isEqualTo(1L);
    }

    // ---------- helpers ----------

    private Long newApplication() {
        return TenantContext.callAs(consumer.getId(),
                () -> service.apply(dataset.getId(), applicant.getId(), null).getId());
    }

    private Long lockVersion(Long id) {
        return jdbcTemplate.queryForObject("SELECT lock_version FROM api_application WHERE id = ?", Long.class, id);
    }

    private static <T> List<Throwable> failuresOf(List<Future<T>> futures) throws InterruptedException {
        List<Throwable> failures = new ArrayList<>();
        for (Future<T> f : futures) {
            try {
                f.get(30, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                failures.add(e.getCause());
            } catch (java.util.concurrent.TimeoutException e) {
                throw new AssertionError("스레드가 30초 안에 끝나지 않았다 (교착 의심)", e);
            }
        }
        return failures;
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
