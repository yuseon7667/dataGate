package com.datagate.openapi.infra;

import com.datagate.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;

import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 학습 테스트 (FR-09): 사용량 제한에 쓸 Redis 동작을 Spring Boot 4.2 + Redis 7에서 확인해 고정한다.
 *
 * <p>궁금했던 것:
 * <ul>
 *   <li>Testcontainers Redis({@code @ServiceConnection(name = "redis")})에 실제로 붙는지. 안 붙으면 기본값 localhost:6379
 *       (docker compose Redis)로 가서 테스트가 엉뚱하게 통과할 수 있다</li>
 *   <li>INCR·EXPIRE·TTL의 반환값</li>
 *   <li>계획한 Lua 스크립트(한도 확인 + INCR + 첫 호출에 EXPIRE)가 원자적으로 동작하는지</li>
 *   <li>Redis에 못 붙을 때 어떤 예외가 나고, 타임아웃 기본값이 얼마인지 (fail-open에서 잡을 예외)</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RedisRateLimitLearningTest {

    /** FR-09 계획의 스크립트. 한도를 다 썼으면 올리지 않고 -1, 아니면 올린 뒤 값. 첫 호출에만 TTL을 건다. */
    private static final String LUA = """
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            if current >= tonumber(ARGV[1]) then
              return -1
            end
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
              redis.call('EXPIRE', KEYS[1], ARGV[2])
            end
            return count
            """;
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>(LUA, Long.class);
    private static final String TTL_SECONDS = "172800";

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RedisConnectionFactory connectionFactory;

    @Autowired
    @Qualifier("redisContainer")
    GenericContainer<?> redisContainer;

    private final List<String> usedKeys = new ArrayList<>();

    private String newKey() {
        String key = "learning:" + UUID.randomUUID();
        usedKeys.add(key);
        return key;
    }

    private Long runScript(String key, int limit) {
        return redis.execute(SCRIPT, List.of(key), String.valueOf(limit), TTL_SECONDS);
    }

    @AfterEach
    void cleanUp() {
        redis.delete(usedKeys);
    }

    @Test
    @DisplayName("StringRedisTemplate이 자동 등록되고, docker compose Redis가 아니라 Testcontainers Redis에 붙는다")
    void connectsToTestcontainer() {
        LettuceConnectionFactory lettuce = (LettuceConnectionFactory) connectionFactory;

        assertThat(lettuce.getHostName()).isEqualTo(redisContainer.getHost());
        assertThat(lettuce.getPort()).isEqualTo(redisContainer.getMappedPort(6379));
        assertThat(redis.execute((org.springframework.data.redis.core.RedisCallback<String>) c -> c.ping()))
                .isEqualTo("PONG");
    }

    @Test
    @DisplayName("INCR: 없는 키는 0으로 보고 1을 돌려주고, 값은 문자열로 저장된다")
    void incrStartsAtOne() {
        String key = newKey();

        assertThat(redis.opsForValue().get(key)).isNull();
        assertThat(redis.opsForValue().increment(key)).isEqualTo(1L);
        assertThat(redis.opsForValue().increment(key)).isEqualTo(2L);
        assertThat(redis.opsForValue().get(key)).isEqualTo("2");
    }

    @Test
    @DisplayName("TTL: 없는 키는 -2, INCR만 한 키는 -1(만료 없음), EXPIRE 뒤에는 남은 초")
    void ttlValues() {
        String key = newKey();

        assertThat(redis.getExpire(key)).isEqualTo(-2L);
        redis.opsForValue().increment(key);
        assertThat(redis.getExpire(key)).isEqualTo(-1L);
        redis.expire(key, Duration.ofSeconds(60));
        assertThat(redis.getExpire(key)).isBetween(1L, 60L);
    }

    @Test
    @DisplayName("Lua: 한도 3이면 1·2·3을 돌려주고, 4번째부터 -1이며 값은 3에서 더 오르지 않는다")
    void scriptStopsAtLimit() {
        String key = newKey();

        assertThat(runScript(key, 3)).isEqualTo(1L);
        assertThat(runScript(key, 3)).isEqualTo(2L);
        assertThat(runScript(key, 3)).isEqualTo(3L);
        assertThat(runScript(key, 3)).isEqualTo(-1L);
        assertThat(runScript(key, 3)).isEqualTo(-1L);
        assertThat(redis.opsForValue().get(key)).isEqualTo("3");
    }

    @Test
    @DisplayName("Lua: 없는 키의 GET은 Lua에서 false라 'or 0'으로 처리되고, 첫 호출에 TTL이 걸린다")
    void scriptSetsTtlOnFirstCall() {
        String key = newKey();

        runScript(key, 3);
        assertThat(redis.getExpire(key)).isBetween(172_000L, 172_800L);
    }

    @Test
    @DisplayName("Lua: 한도 0이면 첫 호출부터 -1이고 키를 만들지 않는다")
    void scriptWithZeroLimit() {
        String key = newKey();

        assertThat(runScript(key, 0)).isEqualTo(-1L);
        assertThat(redis.hasKey(key)).isFalse();
    }

    @Test
    @DisplayName("Lua: 20개를 동시에 실행해도 한도 3만큼만 통과한다 (스크립트 실행 중 다른 명령이 끼어들지 않음)")
    void scriptIsAtomicUnderConcurrency() throws Exception {
        String key = newKey();
        int threads = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Long>> results = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return runScript(key, 3);
                }));
            }
            start.countDown();

            List<Long> values = new ArrayList<>();
            for (Future<Long> f : results) {
                values.add(f.get());
            }
            assertThat(values.stream().filter(v -> v > 0)).containsExactlyInAnyOrder(1L, 2L, 3L);
            assertThat(values.stream().filter(v -> v == -1L)).hasSize(17);
        }
        assertThat(redis.opsForValue().get(key)).isEqualTo("3");
    }

    @Test
    @DisplayName("타임아웃: Lettuce 기본값은 60초이고, application.yml의 spring.data.redis.timeout(200ms)이 적용된다")
    void commandTimeout() {
        LettuceConnectionFactory lettuce = (LettuceConnectionFactory) connectionFactory;

        // 처음 확인할 때는 설정이 없어서 앱의 값도 60초였다. 그래서 FR-09에서 200ms를 설정했다
        assertThat(LettuceClientConfiguration.defaultConfiguration().getCommandTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(lettuce.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofMillis(200));
    }

    @Test
    @DisplayName("Redis에 못 붙으면 RedisConnectionFailureException(DataAccessException 하위)이 난다")
    void unreachableRedisThrowsDataAccessException() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        LettuceConnectionFactory down = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration("localhost", closedPort),
                LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(200)).build());
        down.afterPropertiesSet();
        down.start();
        try {
            StringRedisTemplate template = new StringRedisTemplate(down);

            assertThatThrownBy(() -> template.execute(SCRIPT, List.of("learning:down"), "3", TTL_SECONDS))
                    .isInstanceOf(RedisConnectionFailureException.class)
                    .isInstanceOf(DataAccessException.class);
        } finally {
            down.destroy();
        }
    }
}
