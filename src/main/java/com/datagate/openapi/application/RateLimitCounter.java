package com.datagate.openapi.application;

import java.time.LocalDate;

/**
 * 키별·날짜별 호출 카운터 (FR-09). 구현은 Redis({@code infra.RedisRateLimitCounter}).
 * 인터페이스로 둔 이유: {@link RateLimiter}의 판정·fail-open 로직을 Redis 없이 단위 테스트하기 위해서다.
 */
public interface RateLimitCounter {

    /** 한도에 도달해 올리지 않았음을 뜻하는 반환값. */
    long REJECTED = -1;

    /**
     * 오늘 카운트가 한도보다 작을 때만 1 올린다. 확인과 증가는 원자적이어야 한다 (동시 호출이 한도를 넘지 않게).
     *
     * @return 올린 뒤 값(1 이상), 한도에 도달했으면 {@link #REJECTED}
     * @throws org.springframework.dao.DataAccessException 저장소(Redis)에 접근하지 못했을 때
     */
    long incrementIfBelow(long apiKeyId, LocalDate date, long limit);
}
