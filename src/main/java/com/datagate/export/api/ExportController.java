package com.datagate.export.api;

import com.datagate.common.error.BusinessException;
import com.datagate.common.error.ErrorResponse;
import com.datagate.export.api.dto.ExportJobResponse;
import com.datagate.export.api.dto.ExportRequest;
import com.datagate.export.application.ExportJobService.ExportFile;
import com.datagate.export.application.ExportJobService;
import com.datagate.export.domain.ExportFormat;
import com.datagate.openapi.domain.OpenApiPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/**
 * 대용량 다운로드 Open API (FR-11). {@code /open-api/**} 체인의 API 키 인증과 일일 호출 한도를 그대로 거친다.
 */
@RestController
@RequestMapping("/open-api/v1")
public class ExportController {

    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);
    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    private final ExportJobService exportJobService;

    public ExportController(ExportJobService exportJobService) {
        this.exportJobService = exportJobService;
    }

    /**
     * 데이터셋 전체 다운로드를 요청한다. 파일을 기다리지 않고 202와 jobId를 바로 준다. 상태 조회 주소는 Location 헤더에 있다.
     * 같은 Idempotency-Key로 다시 요청하면 같은 jobId.
     * 400 형식·Idempotency-Key 오류, 404 키의 데이터셋이 아니거나 PUBLISHED가 아님, 409 같은 Idempotency-Key로 다른 형식,
     * 429 키가 가진 작업이 한도에 참 (EXPORT_LIMIT_EXCEEDED. 하루 호출 한도의 429와 코드로 구분한다).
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

    /**
     * 완성된 파일. 404 없는 작업·다른 키의 작업·PUBLISHED가 아닌 데이터셋, 409 아직 만드는 중이거나 실패, 410 보관 기간 지남.
     * 본문이 Resource라 Spring이 파일을 메모리에 올리지 않고 보내고, Range 요청(이어받기)도 처리한다.
     */
    @Operation(summary = "다운로드 파일 받기", description = """
            UTF-8(BOM 없음) CSV 또는 그 CSV를 담은 ZIP이다. 완료 후 24시간 동안 받을 수 있다.
            값은 원본 그대로다. `=`, `+`, `-`, `@`로 시작하는 값은 엑셀에서 열면 수식으로 실행될 수 있으니,
            엑셀에서는 '데이터 가져오기'로 열고 열 형식을 텍스트로 지정하는 것을 권한다.""")
    @GetMapping("/exports/{jobId}/file")
    public ResponseEntity<Resource> file(@AuthenticationPrincipal OpenApiPrincipal principal, @PathVariable long jobId) {
        ExportFile file = exportJobService.getFile(principal, jobId);
        return ResponseEntity.ok()
                .contentType(file.format() == ExportFormat.ZIP ? ZIP : CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.downloadName()).build().toString())
                .body(new FileSystemResource(file.path()));
    }

    /**
     * 파일을 받으려고 {@code Accept: text/csv}로 부르면 공통 처리기의 JSON 오류 본문은 Accept와 맞지 않아 쓰이지 못한다.
     * Content-Type을 직접 정하면 Accept와 상관없이 JSON 오류가 나간다.
     */
    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        return ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorResponse(e.getCode(), e.getMessage()));
    }
}
