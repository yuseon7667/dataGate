package com.datagate.usage.application;

import java.time.LocalDate;
import java.util.Map;

/**
 * 하루 동안 키별로 허용된 호출 수를 읽는 곳 (FR-10). 구현은 Redis({@code RedisDailyCallCountSource}).
 * 인터페이스로 둔 이유: Redis 장애 같은 경우를 메모리 가짜로 단위 테스트한다 (FR-09 {@code RateLimitCounter}와 같은 방식).
 */
public interface DailyCallCountSource {

    /**
     * @return apiKeyId → 그날 허용된 호출 수. 호출이 없던 키는 들어 있지 않다
     * @throws org.springframework.dao.DataAccessException 저장소(Redis)에 접근하지 못함
     */
    Map<Long, Long> countsOf(LocalDate date);
}
