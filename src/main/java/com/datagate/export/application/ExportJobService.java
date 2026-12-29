package com.datagate.export.application;

import com.datagate.common.error.BusinessException;
import com.datagate.export.domain.ExportFormat;
import com.datagate.export.domain.ExportJob;
import com.datagate.export.domain.IdempotencyKey;
import com.datagate.export.infra.ExportJobRepository;
import com.datagate.openapi.application.OpenApiDatasetService;
import com.datagate.openapi.domain.OpenApiPrincipal;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 다운로드 작업 요청과 상태 조회 (FR-11). 파일은 만들지 않고 작업만 등록한다.
 */
@Service
public class ExportJobService {

    static final String NOT_FOUND_MESSAGE = "다운로드 작업을 찾을 수 없습니다.";

    private final ExportJobRepository exportJobRepository;
    private final OpenApiDatasetService datasetService;

    public ExportJobService(ExportJobRepository exportJobRepository, OpenApiDatasetService datasetService) {
        this.exportJobRepository = exportJobRepository;
        this.datasetService = datasetService;
    }

    /**
     * 작업을 등록한다. 같은 API 키가 같은 멱등키로 다시 요청하면 새로 만들지 않고 기존 작업을 돌려준다.
     * 확인 순서: 데이터셋 접근(404) → 멱등키 형식(400) → 같은 멱등키의 다른 형식(409).
     *
     * <p><b>전체를 한 트랜잭션으로 묶지 않는다</b> (NOT_SUPPORTED). 동시 요청에서 진 쪽은 INSERT가 UNIQUE에 걸리는데, 한 트랜잭션이면
     * 그 순간 롤백 대상이 되고 REPEATABLE READ 스냅샷 때문에 이긴 쪽이 커밋한 행도 보이지 않는다.
     * 저장과 재조회가 각자 짧은 트랜잭션이라 이긴 쪽의 작업을 읽어 돌려줄 수 있다.
     *
     * @param rawIdempotencyKey 헤더 값 그대로. 없으면 null
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ExportJob request(OpenApiPrincipal principal, long datasetId, ExportFormat format, String rawIdempotencyKey) {
        datasetService.get(principal, datasetId); // 키의 데이터셋이 아니거나 PUBLISHED가 아니면 404
        IdempotencyKey key = new IdempotencyKey(rawIdempotencyKey);

        Optional<ExportJob> existing = findExisting(principal, key);
        if (existing.isPresent()) {
            return requireSameRequest(existing.get(), format);
        }
        try {
            return exportJobRepository.save(new ExportJob(principal.datasetId(), principal.apiKeyId(), format, key));
        } catch (DataIntegrityViolationException e) {
            ExportJob winner = findExisting(principal, key).orElseThrow(() -> e);
            return requireSameRequest(winner, format);
        }
    }

    /** 다른 API 키의 작업은 없는 작업과 같은 404. */
    @Transactional(readOnly = true)
    public ExportJob get(OpenApiPrincipal principal, long jobId) {
        return exportJobRepository.findByIdAndApiKeyId(jobId, principal.apiKeyId())
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", NOT_FOUND_MESSAGE));
    }

    private Optional<ExportJob> findExisting(OpenApiPrincipal principal, IdempotencyKey key) {
        return exportJobRepository.findByApiKeyIdAndIdempotencyKey(principal.apiKeyId(), key.value());
    }

    /** 키 하나는 데이터셋 하나에 묶여 있어 데이터셋은 항상 같다. 형식만 비교한다. */
    private static ExportJob requireSameRequest(ExportJob job, ExportFormat format) {
        if (job.getFileFormat() != format) {
            throw new BusinessException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                    "같은 Idempotency-Key로 다른 형식을 요청했습니다. 새 Idempotency-Key를 쓰세요.");
        }
        return job;
    }
}
