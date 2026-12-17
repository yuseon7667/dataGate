package com.datagate.dataset.api;

import com.datagate.common.config.JwtConfig;
import com.datagate.common.error.BusinessException;
import com.datagate.dataset.api.dto.DatasetCreateRequest;
import com.datagate.dataset.api.dto.DatasetCreateResponse;
import com.datagate.dataset.api.dto.DatasetDetailResponse;
import com.datagate.dataset.api.dto.DatasetListResponse;
import com.datagate.dataset.api.dto.DatasetStatusResponse;
import com.datagate.dataset.api.dto.DatasetUploadResponse;
import com.datagate.dataset.application.DatasetService;
import com.datagate.dataset.application.DatasetUploadService;
import jakarta.validation.Valid;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 데이터셋 관리 (FR-04 생성·업로드, FR-05 상태 전이, NFR-02 목록, FR-03 단건 조회).
 *
 * <p>생성은 새 데이터셋을 토큰의 테넌트에 넣어야 하므로 tenantId를 넘긴다. 기존 데이터셋 작업(목록·단건 조회·업로드·공개·폐기)은
 * TenantContext(FR-03)와 테넌트 필터로 요청자 테넌트의 데이터셋만 찾으므로 tenantId를 넘기지 않는다.
 */
@RestController
@RequestMapping("/api/datasets")
public class DatasetController {

    private final DatasetService datasetService;
    private final DatasetUploadService datasetUploadService;

    public DatasetController(DatasetService datasetService, DatasetUploadService datasetUploadService) {
        this.datasetService = datasetService;
        this.datasetUploadService = datasetUploadService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public DatasetCreateResponse create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DatasetCreateRequest request) {
        Long tenantId = jwt.<Number>getClaim(JwtConfig.TENANT_ID_CLAIM).longValue();
        return DatasetCreateResponse.from(datasetService.create(tenantId, request.name()));
    }

    /**
     * 요청자 테넌트의 데이터셋 목록 (NFR-02). 조회라 VIEWER도 허용한다. 정렬은 최근 생성 순으로 고정하고 sort 파라미터는 받지 않는다.
     * page는 0부터, size는 1~100 (범위 밖은 400).
     */
    @GetMapping
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public DatasetListResponse list(@RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        return DatasetListResponse.from(datasetService.list(page, size));
    }

    /**
     * 데이터셋 한 건과 컬럼 (FR-03). 조회라 VIEWER도 허용한다.
     * 다른 테넌트의 데이터셋이면 존재 여부를 숨기려고 없는 ID와 같은 404를 준다.
     */
    @GetMapping("/{datasetId}")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'VIEWER')")
    public DatasetDetailResponse get(@PathVariable Long datasetId) {
        return DatasetDetailResponse.from(datasetService.get(datasetId));
    }

    /**
     * CSV를 올려 컬럼과 데이터 행을 교체한다. 이미 데이터가 있으면 전부 바꾸고 업무 버전을 올린다.
     * 다른 테넌트의 데이터셋이면 존재 여부를 숨기려고 403이 아니라 404를 준다.
     */
    @PostMapping("/{datasetId}/upload")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public DatasetUploadResponse upload(@PathVariable Long datasetId,
                                        @RequestPart("file") MultipartFile file) {
        if (file.isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_CSV", "빈 파일입니다.");
        }
        return DatasetUploadResponse.from(datasetUploadService.upload(datasetId, file::getInputStream));
    }

    /**
     * DRAFT → PUBLISHED (FR-05). 상태를 받는 범용 PATCH 대신 동작별 엔드포인트를 둬서 도메인 메서드와 1:1로 맞춘다.
     * 허용 안 된 전이·데이터 없는 공개는 409(INVALID_STATE).
     */
    @PostMapping("/{datasetId}/publish")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public DatasetStatusResponse publish(@PathVariable Long datasetId) {
        return DatasetStatusResponse.from(datasetService.publish(datasetId));
    }

    /** PUBLISHED → DEPRECATED (FR-05). 허용 안 된 전이는 409(INVALID_STATE). */
    @PostMapping("/{datasetId}/deprecate")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public DatasetStatusResponse deprecate(@PathVariable Long datasetId) {
        return DatasetStatusResponse.from(datasetService.deprecate(datasetId));
    }
}
