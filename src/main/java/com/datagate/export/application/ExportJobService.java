package com.datagate.export.application;

import com.datagate.common.error.BusinessException;
import com.datagate.export.domain.ExportFormat;
import com.datagate.export.domain.ExportJob;
import com.datagate.export.domain.IdempotencyKey;
import com.datagate.export.infra.ExportJobRepository;
import com.datagate.openapi.application.OpenApiDatasetService;
import com.datagate.openapi.domain.OpenApiPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;

/**
 * 다운로드 작업 요청, 상태 조회, 완성된 파일 찾기 (FR-11). 파일을 만드는 일은 {@link ExportWorker}가 한다.
 */
@Service
public class ExportJobService {

    private static final Logger log = LoggerFactory.getLogger(ExportJobService.class);
    static final String NOT_FOUND_MESSAGE = "다운로드 작업을 찾을 수 없습니다.";

    private final ExportJobRepository exportJobRepository;
    private final OpenApiDatasetService datasetService;
    private final ExportProperties properties;
    private final Clock clock;

    public ExportJobService(ExportJobRepository exportJobRepository, OpenApiDatasetService datasetService,
                            ExportProperties properties, Clock clock) {
        this.exportJobRepository = exportJobRepository;
        this.datasetService = datasetService;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 작업을 등록한다. 같은 API 키가 같은 멱등키로 다시 요청하면 새로 만들지 않고 기존 작업을 돌려준다.
     * 확인 순서: 데이터셋 접근(404) → 멱등키 형식(400) → 같은 멱등키의 다른 형식(409) → 키별 작업 수(429).
     *
     * <p><b>같은 키의 요청은 api_key 행을 잠가 한 줄로 세운다.</b> 잠그지 않으면 "개수 세기 → 저장" 사이에 다른 요청이 끼어들어 한도를 넘는다.
     * 새 행을 추가하는 경쟁이라 비교할 기존 행이 없어 @Version으로는 막을 수 없다. 다른 키의 요청은 서로 기다리지 않는다.
     *
     * <p>READ COMMITTED인 이유: 잠금을 기다리는 동안 앞 요청이 커밋한 작업이 보여야 한다. REPEATABLE READ면 잠그기 전
     * 데이터셋 조회에서 스냅샷이 정해져, 잠금을 얻은 뒤에도 앞 요청의 작업이 보이지 않는다.
     *
     * @param rawIdempotencyKey 헤더 값 그대로. 없으면 null
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExportJob request(OpenApiPrincipal principal, long datasetId, ExportFormat format, String rawIdempotencyKey) {
        datasetService.get(principal, datasetId); // 키의 데이터셋이 아니거나 PUBLISHED가 아니면 404
        IdempotencyKey key = new IdempotencyKey(rawIdempotencyKey);

        exportJobRepository.lockApiKey(principal.apiKeyId());
        Optional<ExportJob> existing = exportJobRepository.findByApiKeyIdAndIdempotencyKey(principal.apiKeyId(), key.value());
        if (existing.isPresent()) {
            return requireSameRequest(existing.get(), format);
        }
        if (exportJobRepository.countActive(principal.apiKeyId(), LocalDateTime.now(clock)) >= properties.maxJobsPerKey()) {
            throw new BusinessException(HttpStatus.TOO_MANY_REQUESTS, "EXPORT_LIMIT_EXCEEDED",
                    "API 키 하나가 동시에 가질 수 있는 다운로드 작업은 " + properties.maxJobsPerKey()
                            + "개입니다. 기존 파일의 보관 기간이 지난 뒤 다시 요청하세요.");
        }
        return exportJobRepository.save(new ExportJob(principal.datasetId(), principal.apiKeyId(), format, key));
    }

    /** 다른 API 키의 작업은 없는 작업과 같은 404. */
    @Transactional(readOnly = true)
    public ExportJob get(OpenApiPrincipal principal, long jobId) {
        return exportJobRepository.findByIdAndApiKeyId(jobId, principal.apiKeyId())
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", NOT_FOUND_MESSAGE));
    }

    /**
     * 내려받을 파일. 확인 순서: 작업(404) → 데이터셋이 아직 PUBLISHED인지(404) → 완료 여부(409) → 보관 기한(410).
     * 파일을 열지 않고 위치만 돌려준다. 전송하는 동안 트랜잭션(DB 연결)을 잡고 있지 않기 위해서다.
     */
    @Transactional(readOnly = true)
    public ExportFile getFile(OpenApiPrincipal principal, long jobId) {
        ExportJob job = get(principal, jobId);
        datasetService.get(principal, job.getDatasetId()); // 파일을 만든 뒤 폐기된 데이터셋도 막는다

        switch (job.getStatus()) {
            case PENDING, PROCESSING -> throw new BusinessException(HttpStatus.CONFLICT, "EXPORT_NOT_READY",
                    "파일을 만드는 중입니다. 작업 상태가 COMPLETED가 된 뒤 받으세요.");
            case FAILED -> throw new BusinessException(HttpStatus.CONFLICT, "EXPORT_FAILED",
                    "파일을 만들지 못했습니다. 새 Idempotency-Key로 다시 요청하세요.");
            case COMPLETED -> {
            }
        }
        if (job.isExpired(LocalDateTime.now(clock))) {
            throw expired();
        }
        Path path = properties.dir().resolve(job.getFilePath());
        if (!Files.isRegularFile(path)) {
            // 이용자가 할 일은 만료와 같으므로 같은 응답을 주고, 서버 문제는 로그로 남긴다
            log.error("보관 기한 전인데 export 파일이 없습니다: jobId={}, file={}", jobId, path);
            throw expired();
        }
        String extension = job.getFileFormat().name().toLowerCase(Locale.ROOT);
        return new ExportFile(path, "dataset-" + job.getDatasetId() + "-v" + job.getDatasetVersion() + "." + extension, job.getFileFormat());
    }

    private static BusinessException expired() {
        return new BusinessException(HttpStatus.GONE, "EXPORT_EXPIRED",
                "파일 보관 기간이 지났습니다. 새 Idempotency-Key로 다시 요청하세요.");
    }

    /** @param downloadName 이용자에게 보일 파일 이름. 서버 안의 이름과 다르다 */
    public record ExportFile(Path path, String downloadName, ExportFormat format) {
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
