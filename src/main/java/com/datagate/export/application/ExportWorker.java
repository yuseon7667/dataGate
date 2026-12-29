package com.datagate.export.application;

import com.datagate.export.application.ExportJobQueue.ClaimedJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 작업 하나를 처리한다 (FR-11): 잡기 → 파일 생성 → 완료 기록. 세 단계가 각각 다른 트랜잭션이라 이 클래스에는 트랜잭션을 걸지 않는다 (결정 2).
 */
@Component
public class ExportWorker {

    private static final Logger log = LoggerFactory.getLogger(ExportWorker.class);

    private final ExportJobQueue queue;
    private final ExportFileWriter fileWriter;
    private final Path dir;

    public ExportWorker(ExportJobQueue queue, ExportFileWriter fileWriter, ExportProperties properties) {
        this.queue = queue;
        this.fileWriter = fileWriter;
        this.dir = properties.dir();
    }

    /** @return 바로 다음 작업으로 넘어가도 되면 true. 대기 작업이 없거나, 이번 시도가 실패해 잠시 쉬는 게 나으면 false */
    public boolean processNext() {
        Optional<ClaimedJob> claimed = queue.claim();
        return claimed.isPresent() && process(claimed.get());
    }

    private boolean process(ClaimedJob job) {
        long start = System.nanoTime();
        Path file = dir.resolve(job.fileName());
        int datasetVersion;
        try {
            Files.createDirectories(dir);
            datasetVersion = fileWriter.write(job.datasetId(), job.format(), file);
        } catch (ExportSourceUnavailableException e) {
            log.warn("export 실패 (재시도 안 함): jobId={}, {}", job.jobId(), e.getMessage());
            queue.fail(job, e.getMessage());
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("export 시도 실패: jobId={}, attempt={}", job.jobId(), job.attempt(), e);
            deleteQuietly(file);
            queue.failAttempt(job, e.toString());
            return false;
        }

        // 여기서 예외가 나면 커밋됐는지 알 수 없어 파일을 지우지 않는다. 기록되지 않았다면 제한 시간 뒤 다시 잡힌다
        if (!queue.complete(job, datasetVersion, job.fileName())) {
            log.warn("export가 제한 시간을 넘겨 다른 시도로 대체됐습니다: jobId={}, attempt={}", job.jobId(), job.attempt());
            deleteQuietly(file);
            return true;
        }
        log.info("export 완료: jobId={}, datasetVersion={}, format={}, elapsedMs={}",
                job.jobId(), datasetVersion, job.format(), (System.nanoTime() - start) / 1_000_000);
        return true;
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("export 파일을 지우지 못했습니다: {}", file, e);
        }
    }
}
