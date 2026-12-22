package com.datagate.usage.infra;

import com.datagate.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 학습 테스트 (FR-10): 집계 배치가 어제 키를 찾는 데 쓸 SCAN을 Spring Data Redis 4.2.0 + Redis 7에서 확인한다.
 *
 * <p>궁금했던 것:
 * <ul>
 *   <li>{@code StringRedisTemplate.scan(ScanOptions)}이 있고 {@code Cursor<String>}으로 키를 끝까지 돌 수 있는지 (COUNT보다 키가 많을 때)</li>
 *   <li>MATCH 패턴 {@code 접두사:*:{날짜}}가 다른 날짜 키를 섞지 않는지</li>
 *   <li>Cursor를 닫아야 하는지, 닫은 뒤 상태</li>
 *   <li>MGET({@code multiGet})이 키 순서대로 값을 주고, 그 사이 사라진 키는 null인지</li>
 * </ul>
 * 왜 KEYS가 아니라 SCAN인가: KEYS는 전체 키를 한 번에 훑는 동안 Redis(단일 스레드)가 다른 명령을 못 받는다.
 * SCAN은 커서로 조금씩 나눠 읽어 Open API의 rate limit 명령을 오래 막지 않는다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RedisScanLearningTest {

    @Autowired
    StringRedisTemplate redis;

    /** 다른 테스트 키와 섞이지 않게 테스트마다 접두사를 따로 쓴다. 실제 배치 패턴은 rate:*:{yyyyMMdd} */
    private final String prefix = "learnscan" + UUID.randomUUID().toString().substring(0, 8);

    @AfterEach
    void cleanUp() {
        Set<String> keys = redis.keys(prefix + ":*");
        if (!keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    private List<String> scanAll(String pattern, long count) {
        List<String> found = new ArrayList<>();
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(pattern).count(count).build())) {
            cursor.forEachRemaining(found::add);
        }
        return found;
    }

    @Test
    @DisplayName("COUNT(10)보다 키가 많아도(250개) Cursor가 서버 커서를 이어 받아 모두 돌려준다")
    void iteratesBeyondCount() {
        for (int id = 1; id <= 250; id++) {
            redis.opsForValue().set(prefix + ":" + id + ":20261221", String.valueOf(id));
        }

        List<String> found = scanAll(prefix + ":*:20261221", 10);

        // SCAN은 같은 키를 두 번 줄 수 있다(문서상 보장 없음, 리해시 중). 배치는 Set으로 중복을 없앤다
        assertThat(new HashSet<>(found)).hasSize(250);
    }

    @Test
    @DisplayName("MATCH 접두사:*:20261221은 다른 날짜(20261222, 2026122) 키를 섞지 않는다")
    void matchSelectsOnlyThatDate() {
        redis.opsForValue().set(prefix + ":1:20261221", "5");
        redis.opsForValue().set(prefix + ":2:20261221", "7");
        redis.opsForValue().set(prefix + ":1:20261222", "9");
        redis.opsForValue().set(prefix + ":3:2026122", "1");

        assertThat(scanAll(prefix + ":*:20261221", 100))
                .containsExactlyInAnyOrder(prefix + ":1:20261221", prefix + ":2:20261221");
    }

    @Test
    @DisplayName("TTL이 걸린 키도 만료 전이면 SCAN에 나온다. 맞는 키가 없으면 빈 결과(예외 없음)")
    void keysWithTtlAndEmptyResult() {
        redis.opsForValue().set(prefix + ":1:20261221", "3", Duration.ofHours(48));

        assertThat(scanAll(prefix + ":*:20261221", 100)).containsExactly(prefix + ":1:20261221");
        assertThat(scanAll(prefix + ":*:19991231", 100)).isEmpty();
    }

    @Test
    @DisplayName("try-with-resources로 닫으면 isClosed가 true (Cursor는 연결을 잡고 있어 닫아야 한다)")
    void cursorIsClosable() {
        redis.opsForValue().set(prefix + ":1:20261221", "3");

        Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(prefix + ":*").build());
        try (cursor) {
            assertThat(cursor.hasNext()).isTrue();
        }

        assertThat(cursor.isClosed()).isTrue();
    }

    @Test
    @DisplayName("multiGet은 키 순서대로 값을 주고, 없는(그 사이 만료된) 키 자리는 null")
    void multiGetKeepsOrderAndNullForMissing() {
        redis.opsForValue().set(prefix + ":1:20261221", "5");
        redis.opsForValue().set(prefix + ":2:20261221", "7");

        List<String> values = redis.opsForValue().multiGet(
                List.of(prefix + ":2:20261221", prefix + ":9:20261221", prefix + ":1:20261221"));

        assertThat(values).containsExactly("7", null, "5");
    }
}
