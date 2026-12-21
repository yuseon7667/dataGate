package com.datagate.openapi.domain;

/**
 * 사용량 제한 판정 결과 (FR-09). 응답 헤더 X-RateLimit-* 와 Retry-After의 값이 된다.
 *
 * @param allowed           이번 호출을 허용했는지
 * @param limit             오늘 한도 (요금제별)
 * @param remaining         이번 호출 뒤 남은 횟수 (0 이상)
 * @param resetEpochSeconds 한도가 다시 채워지는 시각 (epoch 초)
 * @param retryAfterSeconds 다시 시도할 수 있을 때까지 남은 초
 */
public record RateLimitDecision(boolean allowed, long limit, long remaining,
                                long resetEpochSeconds, long retryAfterSeconds) {

    /** @param used 이번 호출을 포함해 오늘 허용된 호출 수 */
    public static RateLimitDecision allowed(long limit, long used, long resetEpochSeconds, long retryAfterSeconds) {
        return new RateLimitDecision(true, limit, Math.max(0, limit - used), resetEpochSeconds, retryAfterSeconds);
    }

    public static RateLimitDecision rejected(long limit, long resetEpochSeconds, long retryAfterSeconds) {
        return new RateLimitDecision(false, limit, 0, resetEpochSeconds, retryAfterSeconds);
    }
}
