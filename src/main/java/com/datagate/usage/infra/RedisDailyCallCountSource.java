package com.datagate.usage.infra;

import com.datagate.openapi.infra.RedisRateLimitCounter;
import com.datagate.usage.application.DailyCallCountSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

/**
 * FR-09 카운터 키 {@code rate:{apiKeyId}:{yyyyMMdd}}에서 그날의 키별 호출 수를 읽는다 (FR-10).
 * 키 형식은 {@link RedisRateLimitCounter}의 {@code keyPattern}·{@code parseApiKeyId}만 쓴다 (형식을 한 곳에 둔다).
 *
 * <p>왜 KEYS가 아니라 SCAN인가: KEYS는 모든 키를 한 번에 훑는 동안 Redis(단일 스레드)가 다른 명령을 못 받아 Open API의 rate limit이 멈춘다.
 * SCAN은 커서로 나눠 읽는다. 같은 키를 두 번 줄 수 있어 Set으로 모은다 (학습 테스트 {@code RedisScanLearningTest}).
 * 값은 MGET으로 묶어 읽는다. SCAN과 MGET 사이에 만료된 키는 null이라 건너뛴다.
 */
@Component
class RedisDailyCallCountSource implements DailyCallCountSource {

    private static final Logger log = LoggerFactory.getLogger(RedisDailyCallCountSource.class);
    private static final int SCAN_COUNT = 1000;
    private static final int MGET_CHUNK = 1000;

    private final StringRedisTemplate redis;

    RedisDailyCallCountSource(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Map<Long, Long> countsOf(LocalDate date) {
        Set<String> keys = new LinkedHashSet<>();
        ScanOptions options = ScanOptions.scanOptions().match(RedisRateLimitCounter.keyPattern(date)).count(SCAN_COUNT).build();
        try (Cursor<String> cursor = redis.scan(options)) {
            cursor.forEachRemaining(keys::add);
        }

        List<String> keyList = new ArrayList<>(keys);
        Map<Long, Long> counts = new LinkedHashMap<>();
        for (int start = 0; start < keyList.size(); start += MGET_CHUNK) {
            List<String> chunk = keyList.subList(start, Math.min(start + MGET_CHUNK, keyList.size()));
            List<String> values = redis.opsForValue().multiGet(chunk);
            if (values == null) {
                throw new IllegalStateException("MGET이 값을 돌려주지 않았습니다.");
            }
            for (int i = 0; i < chunk.size(); i++) {
                put(counts, chunk.get(i), values.get(i), date);
            }
        }
        return counts;
    }

    private void put(Map<Long, Long> counts, String key, String value, LocalDate date) {
        if (value == null) {
            return;
        }
        OptionalLong apiKeyId = RedisRateLimitCounter.parseApiKeyId(key, date);
        if (apiKeyId.isEmpty()) {
            log.warn("사용량 집계: 형식이 다른 키를 건너뜁니다 ({}).", key);
            return;
        }
        try {
            counts.put(apiKeyId.getAsLong(), Long.parseLong(value));
        } catch (NumberFormatException e) {
            log.warn("사용량 집계: 숫자가 아닌 값을 건너뜁니다 ({}).", key);
        }
    }
}
