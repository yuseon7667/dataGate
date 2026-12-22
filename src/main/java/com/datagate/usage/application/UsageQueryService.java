package com.datagate.usage.application;

import com.datagate.common.error.BusinessException;
import com.datagate.common.tenant.TenantContext;
import com.datagate.usage.domain.UsageDaily;
import com.datagate.usage.domain.UsagePeriod;
import com.datagate.usage.infra.UsageDailyRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 키별 일일 사용량 조회 (FR-10). 키의 소유 테넌트(데이터 제공)·신청 테넌트(이용) 둘 다 볼 수 있다. 둘 다 테넌트 필터가 정한다.
 */
@Service
public class UsageQueryService {

    private final UsageDailyRepository usageDailyRepository;

    public UsageQueryService(UsageDailyRepository usageDailyRepository) {
        this.usageDailyRepository = usageDailyRepository;
    }

    /**
     * 신청의 API 키 사용량을 기간 안에서 날짜 오름차순으로. 집계된 날만 있다 (호출 없음·아직 집계 안 됨은 행 없음).
     * 오늘 값은 아직 Redis에만 있어 들어 있지 않다.
     *
     * @throws BusinessException 404: 없는 신청, 제3 테넌트(필터로 안 보임), 키 미발급 — 응답이 같다
     */
    @Transactional(readOnly = true)
    public DailyUsageView daily(Long applicationId, UsagePeriod period) {
        TenantContext.require();
        Long apiKeyId = usageDailyRepository.findVisibleApiKeyId(applicationId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "발급된 API 키가 없습니다."));
        List<UsageDaily> days = usageDailyRepository.findByApiKeyIdAndUsageDateBetweenOrderByUsageDateAsc(
                apiKeyId, period.from(), period.to());
        return new DailyUsageView(applicationId, period, days);
    }

    public record DailyUsageView(Long applicationId, UsagePeriod period, List<UsageDaily> days) {
    }
}
