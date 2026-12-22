package com.datagate.usage.infra;

import com.datagate.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 학습 테스트 (FR-10): usage_daily 저장에 쓸 upsert({@code INSERT ... ON DUPLICATE KEY UPDATE})를 MySQL 8.4 + Connector/J에서 확인한다.
 *
 * <p>궁금했던 것:
 * <ul>
 *   <li>8.0.20부터 deprecated라고 알려진 {@code VALUES(col)} 대신 행 별칭 {@code AS new ... new.col}이 8.4에서 되는지, VALUES()는 경고가 나는지</li>
 *   <li>같은 값을 다시 넣었을 때(재집계) 결과가 같은지(멱등)</li>
 *   <li>영향 행 수: MySQL 서버는 insert 1 / 변경 2 / 그대로 0이지만, Connector/J 기본값(useAffectedRows=false)은 "찾은 행"을 돌려준다고 알고 있다</li>
 *   <li>{@code rewriteBatchedStatements=true}(application.yml)에서 batchUpdate 결과 배열 → 모두 -2라 행별 결과를 알 수 없다</li>
 * </ul>
 * usage_daily와 같은 복합 PK 모양의 임시 테이블을 만들어 확인한다 (Flyway 대상 아님, 테스트 끝에 지운다).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class UpsertLearningTest {

    private static final String TABLE = "learning_upsert";
    private static final String UPSERT_ALIAS = "INSERT INTO " + TABLE + " (k, d, c) VALUES (?, ?, ?) AS new "
            + "ON DUPLICATE KEY UPDATE c = new.c";

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void createTable() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE);
        jdbcTemplate.execute("CREATE TABLE " + TABLE + " (k BIGINT NOT NULL, d DATE NOT NULL, c BIGINT NOT NULL, PRIMARY KEY (k, d))");
    }

    @AfterEach
    void dropTable() {
        jdbcTemplate.execute("DROP TABLE IF EXISTS " + TABLE);
    }

    private Long count(long k) {
        return jdbcTemplate.queryForObject("SELECT c FROM " + TABLE + " WHERE k = ? AND d = '2026-12-21'", Long.class, k);
    }

    @Test
    @DisplayName("행 별칭(AS new) 문법이 동작하고, 같은 키는 새 값으로 덮어쓴다. 같은 값을 다시 넣어도 결과는 같다")
    void aliasUpsertOverwritesAndIsIdempotent() {
        jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 5L);
        jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 8L);
        jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 8L);

        assertThat(count(1L)).isEqualTo(8L);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + TABLE, Long.class)).isEqualTo(1L);
    }

    @Test
    @DisplayName("영향 행 수 (Connector/J 기본값 = 찾은 행): insert 1, 값 변경 2, 같은 값 1 (서버 기준 0이 아님)")
    void affectedRows() {
        int inserted = jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 5L);
        int changed = jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 8L);
        int unchanged = jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 8L);

        assertThat(inserted).isEqualTo(1);
        assertThat(changed).isEqualTo(2);
        assertThat(unchanged).isEqualTo(1);
    }

    @Test
    @DisplayName("VALUES(col) 문법은 아직 동작하지만 경고(1287, deprecated)를 남긴다. 행 별칭은 경고가 없다")
    void valuesFunctionIsDeprecated() {
        List<Integer> valuesWarnings = warningsOf("INSERT INTO " + TABLE + " (k, d, c) VALUES (1, '2026-12-21', 5) "
                + "ON DUPLICATE KEY UPDATE c = VALUES(c)");
        List<Integer> aliasWarnings = warningsOf("INSERT INTO " + TABLE + " (k, d, c) VALUES (1, '2026-12-21', 6) AS new "
                + "ON DUPLICATE KEY UPDATE c = new.c");

        assertThat(valuesWarnings).contains(1287);
        assertThat(aliasWarnings).isEmpty();
        assertThat(count(1L)).isEqualTo(6L);
    }

    private List<Integer> warningsOf(String sql) {
        return jdbcTemplate.execute((ConnectionCallback<List<Integer>>) connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute(sql);
                List<Integer> codes = new ArrayList<>();
                for (SQLWarning w = statement.getWarnings(); w != null; w = w.getNextWarning()) {
                    codes.add(w.getErrorCode());
                }
                return codes;
            }
        });
    }

    @Test
    @DisplayName("batchUpdate(rewriteBatchedStatements) upsert: 새 행과 기존 행이 섞여도 모두 반영된다. 결과 배열은 모두 SUCCESS_NO_INFO(-2)")
    void batchUpsert() {
        jdbcTemplate.update(UPSERT_ALIAS, 1L, "2026-12-21", 5L);

        int[] result = jdbcTemplate.batchUpdate(UPSERT_ALIAS, List.of(
                new Object[]{1L, "2026-12-21", 9L},
                new Object[]{2L, "2026-12-21", 3L},
                new Object[]{3L, "2026-12-21", 4L}));

        // 여러 행 INSERT 하나로 다시 써서 보내므로 행별 결과를 모른다 → 배치는 영향 행 수에 기대지 않는다
        assertThat(result).containsOnly(Statement.SUCCESS_NO_INFO);
        assertThat(count(1L)).isEqualTo(9L);
        assertThat(count(2L)).isEqualTo(3L);
        assertThat(count(3L)).isEqualTo(4L);
    }
}
