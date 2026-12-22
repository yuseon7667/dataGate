package com.datagate.usage.api;

import com.datagate.usage.api.dto.DailyUsageResponse;
import com.datagate.usage.application.UsageQueryService;
import com.datagate.usage.domain.UsagePeriod;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API 키 일일 사용량 조회 (FR-10). 이용자는 키를 신청 ID로 다루므로 키 발급·폐기와 같은 경로 아래에 둔다.
 * 키의 소유 테넌트·신청 테넌트 모두, 역할 무관(조회 전용).
 */
@RestController
public class UsageController {

    private final UsageQueryService usageQueryService;

    public UsageController(UsageQueryService usageQueryService) {
        this.usageQueryService = usageQueryService;
    }

    /**
     * {@code from}~{@code to}(포함, 최대 31일)의 날짜별 호출 수. 집계된 날만 있다.
     * 기간 오류 400, 없는 신청·제3 테넌트·키 미발급 404.
     */
    @GetMapping("/api/applications/{applicationId}/api-key/usage")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public DailyUsageResponse daily(@PathVariable Long applicationId,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to) {
        UsagePeriod period = UsagePeriod.parse(from, to);
        return DailyUsageResponse.from(usageQueryService.daily(applicationId, period));
    }
}
