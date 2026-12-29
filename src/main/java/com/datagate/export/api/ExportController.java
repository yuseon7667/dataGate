package com.datagate.export.api;

import com.datagate.export.api.dto.ExportJobResponse;
import com.datagate.export.api.dto.ExportRequest;
import com.datagate.export.application.ExportJobService;
import com.datagate.openapi.domain.OpenApiPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 대용량 다운로드 Open API (FR-11). {@code /open-api/**} 체인의 API 키 인증과 일일 호출 한도를 그대로 거친다.
 */
@RestController
@RequestMapping("/open-api/v1")
public class ExportController {

    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final ExportJobService exportJobService;

    public ExportController(ExportJobService exportJobService) {
        this.exportJobService = exportJobService;
    }

    /**
     * 데이터셋 전체 다운로드를 요청한다. 파일을 기다리지 않고 202와 jobId를 바로 준다. 상태 조회 주소는 Location 헤더에 있다.
     * 같은 Idempotency-Key로 다시 요청하면 같은 jobId.
     * 400 형식·Idempotency-Key 오류, 404 키의 데이터셋이 아니거나 PUBLISHED가 아님, 409 같은 Idempotency-Key로 다른 형식.
     */
    @PostMapping("/datasets/{datasetId}/exports")
    public ResponseEntity<ExportJobResponse> request(
            @AuthenticationPrincipal OpenApiPrincipal principal, @PathVariable long datasetId,
            // required = false: 없을 때도 다른 입력 오류와 같은 형식의 400을 주려고 서비스에서 확인한다
            @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody ExportRequest request) {
        ExportJobResponse response = ExportJobResponse.from(
                exportJobService.request(principal, datasetId, request.format(), idempotencyKey));
        return ResponseEntity.accepted()
                .location(URI.create("/open-api/v1/exports/" + response.jobId()))
                .body(response);
    }

    /** 작업 상태. 없거나 다른 API 키의 작업이면 404. */
    @GetMapping("/exports/{jobId}")
    public ExportJobResponse get(@AuthenticationPrincipal OpenApiPrincipal principal, @PathVariable long jobId) {
        return ExportJobResponse.from(exportJobService.get(principal, jobId));
    }
}
