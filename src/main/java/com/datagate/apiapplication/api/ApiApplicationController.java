package com.datagate.apiapplication.api;

import com.datagate.apiapplication.api.dto.ApplicationListResponse;
import com.datagate.apiapplication.api.dto.ApplicationResponse;
import com.datagate.apiapplication.api.dto.IssuedApiKeyResponse;
import com.datagate.apiapplication.api.dto.RejectRequest;
import com.datagate.apiapplication.application.ApiApplicationService;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 활용 신청 조회·승인·반려 (FR-06)와 API 키 발급·폐기 (FR-07). 승인·반려·키 폐기는 데이터셋 소유 테넌트의 OWNER·ADMIN만 (결정 ③),
 * 키 발급은 신청자 본인만.
 * 동작별 엔드포인트를 둬서 도메인 메서드(approve, reject)와 1:1로 맞춘다.
 */
@RestController
@RequestMapping("/api/applications")
public class ApiApplicationController {

    private final ApiApplicationService applicationService;

    public ApiApplicationController(ApiApplicationService applicationService) {
        this.applicationService = applicationService;
    }

    /** 내가 낸 신청 (최근 순). */
    @GetMapping("/mine")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public ApplicationListResponse mine(@AuthenticationPrincipal Jwt jwt,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        return ApplicationListResponse.from(applicationService.listMine(MemberIds.of(jwt), page, size));
    }

    /** 우리 테넌트 데이터셋에 들어온 신청 (최근 순). */
    @GetMapping("/received")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public ApplicationListResponse received(@RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        return ApplicationListResponse.from(applicationService.listReceived(page, size));
    }

    /** 승인. 제3 테넌트 404, 신청 테넌트 403, 이미 처리됨·동시 승인 409. */
    @PostMapping("/{applicationId}/approve")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public ApplicationResponse approve(@AuthenticationPrincipal Jwt jwt, @PathVariable Long applicationId) {
        return ApplicationResponse.from(applicationService.approve(applicationId, MemberIds.of(jwt)));
    }

    /**
     * 승인된 신청의 API 키를 신청자 본인이 발급받는다 (FR-07). 응답의 apiKey(원문)는 이번 한 번만 볼 수 있다.
     * 제3 테넌트 404, 신청자 본인이 아니면 403, 승인 전·데이터셋 폐기·이미 발급 409. 역할은 상관없다(신청과 같다).
     */
    @PostMapping("/{applicationId}/api-key")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public IssuedApiKeyResponse issueKey(@AuthenticationPrincipal Jwt jwt, @PathVariable Long applicationId) {
        return IssuedApiKeyResponse.from(applicationService.issueKey(applicationId, MemberIds.of(jwt)));
    }

    /**
     * API 키 폐기 (FR-07). 데이터셋 소유 테넌트의 OWNER·ADMIN만 (신청자는 폐기 불가).
     * 제3 테넌트·키 미발급 404, 신청 테넌트 403, 이미 폐기·만료 처리됨 409. 응답은 신청과 키 요약(상태 REVOKED).
     */
    @PostMapping("/{applicationId}/api-key/revoke")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public ApplicationResponse revokeKey(@PathVariable Long applicationId) {
        return ApplicationResponse.from(applicationService.revokeKey(applicationId));
    }

    /** 반려. 사유 없음·500자 초과 400, 나머지는 승인과 같다. */
    @PostMapping("/{applicationId}/reject")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public ApplicationResponse reject(@AuthenticationPrincipal Jwt jwt, @PathVariable Long applicationId,
                                      @RequestBody(required = false) RejectRequest request) {
        String reason = request == null ? null : request.reason();
        return ApplicationResponse.from(applicationService.reject(applicationId, MemberIds.of(jwt), reason));
    }
}
