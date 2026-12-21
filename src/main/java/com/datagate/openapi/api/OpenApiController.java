package com.datagate.openapi.api;

import com.datagate.openapi.api.dto.OpenApiDatasetResponse;
import com.datagate.openapi.api.dto.RowPageResponse;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.RequestParam;
import com.datagate.openapi.application.OpenApiDatasetService;
import com.datagate.openapi.domain.OpenApiPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 외부 이용자용 Open API (FR-08). {@code X-API-Key} 헤더로 인증한다 ({@link OpenApiSecurityConfig}).
 * 키 하나로 활용 신청한 데이터셋 하나만 조회할 수 있다.
 */
@RestController
@RequestMapping("/open-api/v1/datasets")
public class OpenApiController {

    private final OpenApiDatasetService datasetService;

    public OpenApiController(OpenApiDatasetService datasetService) {
        this.datasetService = datasetService;
    }

    /**
     * 데이터셋 메타데이터와 컬럼(표준 컬럼명·타입). 행 조회 필터에 쓸 std_name을 여기서 안다.
     * 키의 데이터셋이 아니거나, 없거나, PUBLISHED가 아니면 404.
     */
    @GetMapping("/{datasetId}")
    public OpenApiDatasetResponse get(@AuthenticationPrincipal OpenApiPrincipal principal, @PathVariable long datasetId) {
        return OpenApiDatasetResponse.from(datasetService.get(principal, datasetId));
    }

    /**
     * 행 조회 (row_no 오름차순, keyset 페이징). 예: {@code ?filter.station_nm=강남&size=100&cursor=...}
     * <ul>
     *   <li>필터: {@code filter.{std_name}=값}, 여러 개면 AND, 대소문자·공백까지 정확히 같아야 일치</li>
     *   <li>size: 기본 100, 1~1000. cursor: 앞 응답의 nextCursor</li>
     *   <li>400 알 수 없는 파라미터·중복·없는 컬럼·잘못된 size·cursor, 404 키의 데이터셋이 아니거나 PUBLISHED가 아님,
     *       409 CURSOR_EXPIRED 페이지를 넘기는 사이 재업로드됨</li>
     * </ul>
     */
    @GetMapping("/{datasetId}/rows")
    public RowPageResponse rows(@AuthenticationPrincipal OpenApiPrincipal principal, @PathVariable long datasetId,
                                @RequestParam MultiValueMap<String, String> params) {
        RowQueryParams query = RowQueryParams.from(params);
        return RowPageResponse.from(datasetService.rows(principal, datasetId, query.filters(), query.size(), query.cursor()));
    }
}
