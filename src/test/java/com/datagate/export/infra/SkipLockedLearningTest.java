package com.datagate.export.infra;

import com.datagate.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 학습 테스트 (FR-11 PR B): worker가 작업을 잡을 때 쓸 {@code SELECT ... FOR UPDATE SKIP LOCKED}를 MySQL 8.4에서 확인한다.
 *
 * <p>궁금했던 것:
 * <ul>
 *   <li>다른 트랜잭션이 잠근 작업은 기다리지 않고 건너뛰어 다음 작업을 주는지, 남은 게 없으면 바로 빈 결과인지</li>
 *   <li>잡은 쪽이 롤백하면(서버가 죽는 경우 포함) 그 작업을 다시 잡을 수 있는지</li>
 *   <li>대기 작업이 없을 때의 조회가 새 작업 INSERT(이용자 요청)를 막는지. REPEATABLE READ는 빈 구간도 잠근다(gap lock)고 알고 있다</li>
 * </ul>
 * export_job과 컬럼·인덱스가 같은 임시 테이블을 쓴다 (CREATE TABLE LIKE는 FK를 복사하지 않는다).
 * 두 번째 트랜잭션은 REQUIRES_NEW로 연다. 같은 스레드여도 DB 연결이 달라 서로 다른 worker와 같다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class SkipLockedLearningTest {

    private static final String TABLE = "learning_skip_locked";
    private static final String CLAIM = "SELECT id FROM " + TABLE
            + " WHERE status = 'PENDING' ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED";

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void createTable() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE);
        jdbcTemplate.execute("CREATE TABLE " + TABLE + " LIKE export_job");
    }

    @AfterEach
    void dropTable() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE);
    }

    @ParameterizedTest
    @EnumSource(value = Isolation.class, names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("다른 worker가 잠근 작업은 건너뛰고 다음 작업을 준다. 남은 게 없으면 기다리지 않고 빈 결과")
    void skipsLockedRows(Isolation isolation) {
        insertPending(1);
        insertPending(2);

        newTransaction(isolation).executeWithoutResult(first -> {
            assertThat(claim()).containsExactly(1L);
            newTransaction(isolation).executeWithoutResult(second -> {
                assertThat(claim()).containsExactly(2L);
                newTransaction(isolation).executeWithoutResult(third -> assertThat(claim()).isEmpty());
            });
        });
    }

    @Test
    @DisplayName("비교: SKIP LOCKED가 없으면 앞 worker가 끝날 때까지 기다리다 잠금 대기 시간 초과로 실패한다")
    void withoutSkipLockedWaits() {
        insertPending(1);
        insertPending(2);

        newTransaction(Isolation.READ_COMMITTED).executeWithoutResult(first -> {
            assertThat(claim()).containsExactly(1L);
            assertThatThrownBy(() -> withShortLockWait(Isolation.READ_COMMITTED,
                    () -> jdbcTemplate.queryForList(CLAIM.replace(" SKIP LOCKED", ""), Long.class)))
                    .isInstanceOf(PessimisticLockingFailureException.class);
        });
    }

    @Test
    @DisplayName("잡은 쪽이 롤백하면 상태 변경도 취소되어 다른 worker가 다시 잡는다. 커밋하면 더 이상 잡히지 않는다")
    void rollbackReleasesJob() {
        insertPending(1);

        newTransaction(Isolation.READ_COMMITTED).executeWithoutResult(status -> {
            claimAndStart();
            status.setRollbackOnly();
        });
        newTransaction(Isolation.READ_COMMITTED).executeWithoutResult(status ->
                assertThat(claimAndStart()).containsExactly(1L));

        newTransaction(Isolation.READ_COMMITTED).executeWithoutResult(status -> assertThat(claim()).isEmpty());
    }

    @Test
    @DisplayName("REPEATABLE READ: 대기 작업이 없는 조회도 빈 구간을 잠가, 그 트랜잭션이 끝날 때까지 새 작업 INSERT가 막힌다")
    void emptyPollBlocksInsertInRepeatableRead() {
        newTransaction(Isolation.REPEATABLE_READ).executeWithoutResult(poll -> {
            assertThat(claim()).isEmpty();
            assertThatThrownBy(() -> withShortLockWait(Isolation.REPEATABLE_READ, () -> insertPending(1)))
                    .isInstanceOf(PessimisticLockingFailureException.class);
        });
    }

    @Test
    @DisplayName("READ COMMITTED: 대기 작업이 없는 조회는 INSERT를 막지 않는다")
    void emptyPollDoesNotBlockInsertInReadCommitted() {
        newTransaction(Isolation.READ_COMMITTED).executeWithoutResult(poll -> {
            assertThat(claim()).isEmpty();
            withShortLockWait(Isolation.REPEATABLE_READ, () -> insertPending(1));
        });

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + TABLE, Long.class)).isEqualTo(1L);
    }

    private List<Long> claim() {
        return jdbcTemplate.queryForList(CLAIM, Long.class);
    }

    private List<Long> claimAndStart() {
        List<Long> ids = claim();
        ids.forEach(id -> jdbcTemplate.update("UPDATE " + TABLE + " SET status = 'PROCESSING' WHERE id = ?", id));
        return ids;
    }

    private void insertPending(long id) {
        jdbcTemplate.update("INSERT INTO " + TABLE + " (id, dataset_id, api_key_id, file_format, status, idempotency_key, created_at, updated_at)"
                + " VALUES (?, 1, 1, 'CSV', 'PENDING', ?, NOW(), NOW())", id, "req-" + id);
    }

    private TransactionTemplate newTransaction(Isolation isolation) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setIsolationLevel(isolation.value());
        return template;
    }

    /** 새 트랜잭션에서 잠금을 1초만 기다린다 (기본 50초). 연결은 풀로 돌아가므로 값을 되돌려 놓는다. */
    private void withShortLockWait(Isolation isolation, Runnable action) {
        newTransaction(isolation).executeWithoutResult(status -> {
            jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = 1");
            try {
                action.run();
            } finally {
                jdbcTemplate.execute("SET SESSION innodb_lock_wait_timeout = DEFAULT");
            }
        });
    }
}
