package com.datagate.openapi.infra;

import com.datagate.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 학습 테스트 (FR-08 PR B): data_row 필터에 쓸 {@code JSON_UNQUOTE(JSON_EXTRACT(payload, ?)) = ?} 비교가 MySQL 8.4에서 어떻게 동작하는지 고정한다.
 *
 * <p>궁금했던 것: JSON_UNQUOTE 결과의 collation 때문에 대소문자를 구분하는지, JDBC 파라미터로 넘긴 경로·한글 값이 그대로 맞는지.
 * 실제 data_row 컬럼과 같은 JSON 타입이 되도록 {@code CAST(? AS JSON)}으로 만든 값에 같은 식을 쓴다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class JsonValueComparisonLearningTest {

    private static final String SQL = "SELECT JSON_UNQUOTE(JSON_EXTRACT(CAST(? AS JSON), ?)) = ?";
    private static final String PAYLOAD = "{\"station_nm\":\"Gangnam 강남\",\"line_cd\":\"2\",\"memo\":\"\"}";

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Boolean matches(String path, String value) {
        Integer result = jdbcTemplate.queryForObject(SQL, Integer.class, PAYLOAD, path, value);
        return result == null ? null : result == 1;
    }

    @Test
    @DisplayName("JSON_UNQUOTE 결과의 collation은 utf8mb4_bin이다")
    void collationIsBinary() {
        String collation = jdbcTemplate.queryForObject(
                "SELECT COLLATION(JSON_UNQUOTE(JSON_EXTRACT(CAST(? AS JSON), '$.station_nm')))", String.class, PAYLOAD);
        assertThat(collation).isEqualTo("utf8mb4_bin");
    }

    @Test
    @DisplayName("같음 비교는 대소문자를 구분하고 부분 일치가 아니다")
    void caseSensitiveMatch() {
        assertThat(matches("$.station_nm", "Gangnam 강남")).isTrue();
        assertThat(matches("$.station_nm", "gangnam 강남")).isFalse();
        assertThat(matches("$.station_nm", "Gangnam")).isFalse();
    }

    @Test
    @DisplayName("함정: utf8mb4_bin은 PAD SPACE라 뒤 공백을 무시한다 ('강남 '도 일치)")
    void binCollationIgnoresTrailingSpace() {
        String padAttribute = jdbcTemplate.queryForObject(
                "SELECT PAD_ATTRIBUTE FROM information_schema.COLLATIONS WHERE COLLATION_NAME = 'utf8mb4_bin'", String.class);
        assertThat(padAttribute).isEqualTo("PAD SPACE");
        assertThat(matches("$.station_nm", "Gangnam 강남 ")).isTrue();
    }

    @Test
    @DisplayName("COLLATE utf8mb4_0900_bin(NO PAD)을 붙이면 뒤 공백까지 정확히 비교하고, 대소문자 구분·한글 일치는 그대로")
    void noPadCollationIsExact() {
        String sql = "SELECT JSON_UNQUOTE(JSON_EXTRACT(CAST(? AS JSON), ?)) = ? COLLATE utf8mb4_0900_bin";
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, PAYLOAD, "$.station_nm", "Gangnam 강남")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, PAYLOAD, "$.station_nm", "Gangnam 강남 ")).isZero();
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, PAYLOAD, "$.station_nm", "gangnam 강남")).isZero();
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, PAYLOAD, "$.memo", "")).isEqualTo(1);
    }

    @Test
    @DisplayName("빈 문자열 값은 빈 문자열로 찾는다, 숫자처럼 보이는 값도 문자열 비교")
    void emptyAndNumericLookingValues() {
        assertThat(matches("$.memo", "")).isTrue();
        assertThat(matches("$.line_cd", "2")).isTrue();
        assertThat(matches("$.line_cd", "02")).isFalse();
    }

    @Test
    @DisplayName("없는 키는 NULL이라 어떤 값과도 일치하지 않는다 (= 결과가 NULL)")
    void missingKeyIsNull() {
        assertThat(matches("$.nothing", "")).isNull();
    }

    @Test
    @DisplayName("SQL 조각처럼 보이는 값도 파라미터라 그냥 문자열로 비교된다")
    void injectionLikeValueIsJustText() {
        assertThat(matches("$.station_nm", "' OR 1=1 --")).isFalse();
    }
}
