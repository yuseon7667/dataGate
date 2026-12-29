package com.datagate.export.application;

import com.datagate.export.domain.ExportFormat;
import com.datagate.export.domain.ExportJob;
import com.datagate.export.infra.ExportJobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * export_job 테이블을 작업 큐로 쓴다 (FR-11 결정 2·3). 메서드마다 짧은 트랜잭션 하나라, 파일을 만드는 동안에는 작업 행을 잠그지 않는다.
 *
 * <p>작업을 잡는 트랜잭션은 READ COMMITTED다. 기본값 REPEATABLE READ에서는 대기 작업이 없는 조회도 빈 구간을 잠가(gap lock)
 * 그 순간 이용자의 새 요청 INSERT가 기다린다 (SkipLockedLearningTest).
 */
@Service
public class ExportJobQueue {

    private final ExportJobRepository exportJobRepository;
    private final ExportProperties properties;
    private final Clock clock;

    public ExportJobQueue(ExportJobRepository exportJobRepository, ExportProperties properties, Clock clock) {
        this.exportJobRepository = exportJobRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /** 가장 오래된 대기 작업 하나를 PROCESSING으로 바꾸고 돌려준다. 여러 worker가 동시에 불러도 같은 작업을 받지 않는다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<ClaimedJob> claim() {
        return exportJobRepository.lockNextPending().map(job -> {
            job.start(LocalDateTime.now(clock));
            return new ClaimedJob(job.getId(), job.getDatasetId(), job.getFileFormat(), job.getAttemptCount());
        });
    }

    /**
     * 제한 시간을 넘긴 PROCESSING 작업 하나를 다시 대기시킨다. 시도를 다 썼으면 FAILED.
     *
     * @return 처리한 작업이 있으면 true (더 있을 수 있다)
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean recoverStale() {
        LocalDateTime startedBefore = LocalDateTime.now(clock).minus(properties.processingTimeout());
        Optional<ExportJob> stale = exportJobRepository.lockNextStale(startedBefore);
        stale.ifPresent(job -> job.failAttempt("제한 시간(" + properties.processingTimeout() + ") 안에 끝나지 않았습니다."));
        return stale.isPresent();
    }

    /** @return false면 이미 다른 worker가 다시 잡은 작업이라 기록하지 않았다. 호출한 쪽이 만든 파일을 지운다 */
    @Transactional
    public boolean complete(ClaimedJob claimed, int datasetVersion, String fileName) {
        LocalDateTime now = LocalDateTime.now(clock);
        return updateIfCurrent(claimed, job -> job.complete(datasetVersion, fileName, now, now.plus(properties.retention())));
    }

    /** 이번 시도 실패. 시도가 남았으면 다시 대기한다. */
    @Transactional
    public boolean failAttempt(ClaimedJob claimed, String errorMessage) {
        return updateIfCurrent(claimed, job -> job.failAttempt(errorMessage));
    }

    /** 재시도 없이 실패. */
    @Transactional
    public boolean fail(ClaimedJob claimed, String errorMessage) {
        return updateIfCurrent(claimed, job -> job.fail(errorMessage));
    }

    /** 잡을 때의 시도 번호가 그대로일 때만 바꾼다. 늦게 끝난 worker가 새 시도의 결과를 덮어쓰지 못한다. */
    private boolean updateIfCurrent(ClaimedJob claimed, Consumer<ExportJob> change) {
        Optional<ExportJob> current = exportJobRepository.lockById(claimed.jobId())
                .filter(job -> job.isProcessingAttempt(claimed.attempt()));
        current.ifPresent(change);
        return current.isPresent();
    }

    /** @param attempt 몇 번째 시도인지 (1부터). 완료·실패를 기록할 때 아직 유효한 시도인지 확인하는 데 쓴다 */
    public record ClaimedJob(long jobId, long datasetId, ExportFormat format, int attempt) {

        /** 시도마다 이름이 달라, 늦게 끝난 worker와 새 worker가 같은 파일에 쓰지 않는다. */
        public String fileName() {
            return jobId + "-" + attempt + "." + format.name().toLowerCase(Locale.ROOT);
        }
    }
}
