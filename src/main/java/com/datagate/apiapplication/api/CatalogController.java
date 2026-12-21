package com.datagate.apiapplication.api;

import com.datagate.apiapplication.api.dto.ApplicationResponse;
import com.datagate.apiapplication.api.dto.ApplyRequest;
import com.datagate.apiapplication.api.dto.CatalogListResponse;
import com.datagate.apiapplication.application.ApiApplicationService;
import com.datagate.apiapplication.application.CatalogService;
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
 * 공개 카탈로그와 활용 신청 (FR-06). 다른 테넌트의 PUBLISHED 데이터셋을 찾고 신청한다. 모든 역할 허용 (결정 ③).
 */
@RestController
@RequestMapping("/api/catalog/datasets")
public class CatalogController {

    private final CatalogService catalogService;
    private final ApiApplicationService applicationService;

    public CatalogController(CatalogService catalogService, ApiApplicationService applicationService) {
        this.catalogService = catalogService;
        this.applicationService = applicationService;
    }

    /** 다른 테넌트의 PUBLISHED 데이터셋 목록 (최근 생성 순). page는 0부터, size는 1~100. */
    @GetMapping
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public CatalogListResponse list(@RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        return CatalogListResponse.from(catalogService.list(page, size));
    }

    /**
     * 활용 신청. 없거나 PUBLISHED가 아닌 데이터셋 404, 자기 테넌트 데이터셋 400, 진행 중인 신청이 있으면 409.
     */
    @PostMapping("/{datasetId}/applications")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public ApplicationResponse apply(@AuthenticationPrincipal Jwt jwt, @PathVariable Long datasetId,
                                     @RequestBody(required = false) ApplyRequest request) {
        String reason = request == null ? null : request.reason();
        return ApplicationResponse.from(applicationService.apply(datasetId, MemberIds.of(jwt), reason));
    }
}
