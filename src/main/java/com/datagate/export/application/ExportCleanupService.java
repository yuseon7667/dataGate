package com.datagate.export.application;

import com.datagate.export.domain.ExportJob;
import com.datagate.export.domain.ExportJobStatus;
import com.datagate.export.infra.ExportJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 다운로드 파일 정리 (FR-11 결정 5). 파일 하나를 지우지 못해도 나머지는 계속하고, 남은 것은 다음 차례에 다시 시도한다.
 *
 * <p>트랜잭션을 걸지 않는다. 파일을 지우는 동안 DB 연결을 잡지 않고, 작업 하나씩 저장한다.
 */
@Service
public class ExportCleanupService {

    private static final Logger log = LoggerFactory.getLogger(ExportCleanupService.class);

    /** worker가 만드는 파일 이름({@code {jobId}-{시도}.csv|zip}). 저장 폴더를 잘못 지정해도 다른 파일은 지우지 않는다. */
    private static final Pattern EXPORT_FILE = Pattern.compile("(\\d{1,18})-(\\d{1,9})\\.(csv|zip)");

    private final ExportJobRepository exportJobRepository;
    private final ExportProperties properties;
    private final Clock clock;

    public ExportCleanupService(ExportJobRepository exportJobRepository, ExportProperties properties, Clock clock) {
        this.exportJobRepository = exportJobRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 보관 기한이 된 파일을 지우고 작업의 파일 이름을 비운다.
     * 파일을 먼저 지운다. DB를 먼저 비우면 중간에 실패했을 때 어느 작업의 것인지 모르는 파일이 남는다.
     *
     * @return 정리한 작업 수
     */
    public int deleteExpired() {
        LocalDateTime now = LocalDateTime.now(clock);
        int deleted = 0;
        for (ExportJob job : exportJobRepository.findByStatusAndFilePathIsNotNullAndExpiresAtLessThanEqual(ExportJobStatus.COMPLETED, now)) {
            if (delete(properties.dir().resolve(job.getFilePath()))) {
                job.removeFile(now);
                exportJobRepository.save(job);
                deleted++;
            }
        }
        return deleted;
    }

    /**
     * 완료 기록이 없는 오래된 파일을 지운다. 파일을 만들다 서버가 죽으면 남는다.
     * 보관 기간보다 오래됐고, 작업에 기록돼 있지 않고, 지금 만들고 있는 시도의 것도 아닌 파일만 지운다.
     *
     * @return 지운 파일 수
     */
    public int deleteOrphans() throws IOException {
        if (!Files.isDirectory(properties.dir())) {
            return 0; // 아직 파일을 만든 적이 없다
        }
        List<Path> files;
        try (Stream<Path> list = Files.list(properties.dir())) {
            files = list.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList();
        }
        Instant modifiedBefore = clock.instant().minus(properties.retention());
        int deleted = 0;
        for (Path file : files) {
            Matcher name = EXPORT_FILE.matcher(file.getFileName().toString());
            if (name.matches() && isOlderThan(file, modifiedBefore)
                    && !isInUse(Long.parseLong(name.group(1)), Integer.parseInt(name.group(2)), name.group())
                    && delete(file)) {
                deleted++;
            }
        }
        return deleted;
    }

    private boolean isInUse(long jobId, int attempt, String fileName) {
        return exportJobRepository.findById(jobId)
                .filter(job -> fileName.equals(job.getFilePath()) || job.isProcessingAttempt(attempt))
                .isPresent();
    }

    private static boolean isOlderThan(Path file, Instant instant) {
        try {
            return Files.getLastModifiedTime(file).toInstant().isBefore(instant);
        } catch (IOException e) {
            return false; // 그 사이 지워졌거나 읽을 수 없는 파일은 건드리지 않는다
        }
    }

    private static boolean delete(Path file) {
        try {
            Files.deleteIfExists(file);
            return true;
        } catch (IOException e) {
            log.warn("export 파일을 지우지 못했습니다. 다음 차례에 다시 시도합니다: {}", file, e);
            return false;
        }
    }
}
