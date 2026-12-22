package com.datagate.openapi.application;

import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.openapi.domain.RateLimitDecision;
import com.datagate.openapi.domain.RateLimitWindow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * Open API 호출 한 건을 세고 허용 여부를 정한다 (FR-09).
 *
 * <ul>
 *   <li>단위: API 키별, 하루 고정 창 ({@link RateLimitWindow})</li>
 *   <li>한도: 키의 신청 테넌트 요금제 ({@link OpenApiPrincipal#plan()}, 결정 1)</li>
 *   <li>거부된 호출은 세지 않는다. 카운트 = 오늘 허용된 호출 수 (FR-10 집계와 같은 뜻)</li>
 *   <li>카운터(Redis)에 접근하지 못하면 <b>통과시킨다 (fail-open, 결정 2)</b>. 사용량 제한은 보호 장치라서
 *       Redis 장애로 Open API 전체를 막지 않는다. 대신 그동안은 한도가 없다</li>
 * </ul>
 */
@Service
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private final RateLimitCounter counter;
    private final RateLimitProperties properties;
    private final Clock clock;

    public RateLimiter(RateLimitCounter counter, RateLimitProperties properties, Clock clock) {
        this.counter = counter;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @return 판정 결과. <b>비어 있으면 카운터 장애로 확인하지 못한 것</b>이고, 호출자는 요청을 통과시키고 헤더를 붙이지 않는다
     */
    public Optional<RateLimitDecision> check(OpenApiPrincipal principal) {
        Instant now = clock.instant();
        RateLimitWindow window = RateLimitWindow.of(now, properties.zone());
        long limit = properties.limitOf(principal.plan());
        long reset = window.resetAt().getEpochSecond();
        long retryAfter = window.secondsUntilReset(now);

        long count;
        try {
            count = counter.incrementIfBelow(principal.apiKeyId(), window.date(), limit);
        } catch (DataAccessException e) {
            // 장애 동안 매 요청 찍히므로 스택 없이 한 줄만 남긴다
            log.warn("사용량 제한 카운터 접근 실패, 요청을 통과시킵니다 (fail-open). apiKeyId={}, cause={}",
                    principal.apiKeyId(), e.toString());
            return Optional.empty();
        }

        if (count == RateLimitCounter.REJECTED) {
            log.info("일일 호출 한도 초과. apiKeyId={}, plan={}, limit={}", principal.apiKeyId(), principal.plan(), limit);
            return Optional.of(RateLimitDecision.rejected(limit, reset, retryAfter));
        }
        return Optional.of(RateLimitDecision.allowed(limit, count, reset, retryAfter));
    }
}
