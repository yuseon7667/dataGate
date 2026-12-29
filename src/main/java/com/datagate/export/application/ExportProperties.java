package com.datagate.export.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;

/**
 * 다운로드 worker 설정 (datagate.export.*, FR-11).
 *
 * @param dir               파일 저장 폴더
 * @param batchSize         한 번에 읽을 행 수. 메모리 사용량이 이 값에 비례한다
 * @param retention         완료된 파일 보관 기간
 * @param processingTimeout PROCESSING이 이 시간을 넘으면 멈춘 작업으로 보고 다시 잡는다
 * @param maxJobsPerKey     API 키 하나가 동시에 가질 수 있는 작업 수 (대기·처리 중 + 보관 기간이 남은 완료)
 */
@ConfigurationProperties(prefix = "datagate.export")
public record ExportProperties(Path dir, int batchSize, Duration retention, Duration processingTimeout, int maxJobsPerKey) {

    public ExportProperties {
        if (dir == null || dir.toString().isBlank()) {
            throw new IllegalStateException("datagate.export.dir은 필수입니다.");
        }
        if (batchSize < 1) {
            throw new IllegalStateException("datagate.export.batch-size는 1 이상이어야 합니다.");
        }
        if (maxJobsPerKey < 1) {
            throw new IllegalStateException("datagate.export.max-jobs-per-key는 1 이상이어야 합니다.");
        }
        requirePositive(retention, "retention");
        requirePositive(processingTimeout, "processing-timeout");
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || !value.isPositive()) {
            throw new IllegalStateException("datagate.export." + name + "은 0보다 커야 합니다.");
        }
    }
}
