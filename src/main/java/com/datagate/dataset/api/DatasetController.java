package com.datagate.dataset.api;

import com.datagate.common.config.JwtConfig;
import com.datagate.dataset.api.dto.DatasetCreateRequest;
import com.datagate.dataset.api.dto.DatasetCreateResponse;
import com.datagate.dataset.application.DatasetService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 데이터셋 관리 (FR-04). 목록·단건 조회는 테넌트 필터(FR-03) 적용 후에 추가한다.
 */
@RestController
@RequestMapping("/api/datasets")
public class DatasetController {

    private final DatasetService datasetService;

    public DatasetController(DatasetService datasetService) {
        this.datasetService = datasetService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public DatasetCreateResponse create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DatasetCreateRequest request) {
        Long tenantId = jwt.<Number>getClaim(JwtConfig.TENANT_ID_CLAIM).longValue();
        return DatasetCreateResponse.from(datasetService.create(tenantId, request.name()));
    }
}
