package com.datagate.export.domain;

import com.datagate.common.error.InvalidStateException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExportJobTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 29, 12, 0);

    @Test
    @DisplayName("새 작업은 PENDING, 시도 0회")
    void created() {
        ExportJob job = pending();

        assertThat(job.getStatus()).isEqualTo(ExportJobStatus.PENDING);
        assertThat(job.getAttemptCount()).isZero();
        assertThat(job.getStartedAt()).isNull();
    }

    @Test
    @DisplayName("PENDING → PROCESSING: 시작 시각과 시도 횟수를 남긴다")
    void start() {
        ExportJob job = processing();

        assertThat(job.getStatus()).isEqualTo(ExportJobStatus.PROCESSING);
        assertThat(job.getStartedAt()).isEqualTo(NOW);
        assertThat(job.getAttemptCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("PROCESSING → COMPLETED: 버전·경로·완료 시각·보관 기한을 남긴다")
    void complete() {
        ExportJob job = completed();

        assertThat(job.getStatus()).isEqualTo(ExportJobStatus.COMPLETED);
        assertThat(job.getDatasetVersion()).isEqualTo(3);
        assertThat(job.getFilePath()).isEqualTo("1.csv");
        assertThat(job.getCompletedAt()).isEqualTo(NOW);
        assertThat(job.getExpiresAt()).isEqualTo(NOW.plusHours(24));
    }

    @Test
    @DisplayName("PROCESSING → FAILED: 원인을 남긴다")
    void fail() {
        ExportJob job = failed();

        assertThat(job.getStatus()).isEqualTo(ExportJobStatus.FAILED);
        assertThat(job.getErrorMessage()).isEqualTo("disk full");
    }

    @Test
    @DisplayName("PENDING이 아니면 시작할 수 없고 상태·시도 횟수가 그대로다")
    void startRejected() {
        for (ExportJob job : new ExportJob[]{processing(), completed(), failed()}) {
            ExportJobStatus before = job.getStatus();
            assertThatThrownBy(() -> job.start(NOW)).isInstanceOf(InvalidStateException.class);
            assertThat(job.getStatus()).isEqualTo(before);
            assertThat(job.getAttemptCount()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("PROCESSING이 아니면 완료·실패로 바꿀 수 없다")
    void finishRejected() {
        for (ExportJob job : new ExportJob[]{pending(), completed(), failed()}) {
            ExportJobStatus before = job.getStatus();
            assertThatThrownBy(() -> job.complete(9, "x", NOW, NOW)).isInstanceOf(InvalidStateException.class);
            assertThatThrownBy(() -> job.fail("x")).isInstanceOf(InvalidStateException.class);
            assertThatThrownBy(() -> job.failAttempt("x")).isInstanceOf(InvalidStateException.class);
            assertThat(job.getStatus()).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("시도 실패: 2번째까지는 PENDING으로 돌아가고 3번째는 FAILED")
    void failAttempt() {
        ExportJob job = pending();
        for (int attempt = 1; attempt <= 2; attempt++) {
            job.start(NOW);
            job.failAttempt("e" + attempt);
            assertThat(job.getStatus()).isEqualTo(ExportJobStatus.PENDING);
            assertThat(job.getAttemptCount()).isEqualTo(attempt);
            assertThat(job.getStartedAt()).isNull();
        }
        job.start(NOW);
        job.failAttempt("e3");

        assertThat(job.getStatus()).isEqualTo(ExportJobStatus.FAILED);
        assertThat(job.getAttemptCount()).isEqualTo(3);
        assertThat(job.getErrorMessage()).isEqualTo("e3");
    }

    @Test
    @DisplayName("재시도로 완료하면 앞선 실패 원인을 지운다")
    void completeClearsError() {
        ExportJob job = processing();
        job.failAttempt("disk full");
        job.start(NOW);
        job.complete(1, "1-2.csv", NOW, NOW.plusHours(24));

        assertThat(job.getErrorMessage()).isNull();
    }

    @Test
    @DisplayName("시도 번호가 같고 PROCESSING일 때만 유효한 시도다")
    void isProcessingAttempt() {
        ExportJob job = processing();
        assertThat(job.isProcessingAttempt(1)).isTrue();

        job.failAttempt("timeout");
        assertThat(job.isProcessingAttempt(1)).isFalse();

        job.start(NOW);
        assertThat(job.isProcessingAttempt(1)).isFalse();
        assertThat(job.isProcessingAttempt(2)).isTrue();
    }

    @Test
    @DisplayName("실패 원인은 1000자까지만 남긴다")
    void errorMessageIsTruncated() {
        ExportJob job = processing();
        job.fail("x".repeat(1001));

        assertThat(job.getErrorMessage()).hasSize(1000);
    }

    @Test
    @DisplayName("보관 기한 정각부터 만료다. 만료 전에는 파일을 지웠다고 기록할 수 없다")
    void expiry() {
        ExportJob job = completed();
        LocalDateTime expiresAt = NOW.plusHours(24);

        assertThat(job.isExpired(expiresAt.minusSeconds(1))).isFalse();
        assertThatThrownBy(() -> job.removeFile(expiresAt.minusSeconds(1))).isInstanceOf(InvalidStateException.class);
        assertThat(job.getFilePath()).isEqualTo("1.csv");

        assertThat(job.isExpired(expiresAt)).isTrue();
        job.removeFile(expiresAt);
        assertThat(job.getFilePath()).isNull();
        assertThat(job.getStatus()).isEqualTo(ExportJobStatus.COMPLETED);
    }

    @Test
    @DisplayName("완료되지 않은 작업은 만료되지 않는다")
    void unfinishedNeverExpires() {
        for (ExportJob job : new ExportJob[]{pending(), processing(), failed()}) {
            assertThat(job.isExpired(NOW.plusYears(1))).isFalse();
        }
    }

    private static ExportJob pending() {
        return new ExportJob(1L, 2L, ExportFormat.CSV, new IdempotencyKey("k"));
    }

    private static ExportJob processing() {
        ExportJob job = pending();
        job.start(NOW);
        return job;
    }

    private static ExportJob completed() {
        ExportJob job = processing();
        job.complete(3, "1.csv", NOW, NOW.plusHours(24));
        return job;
    }

    private static ExportJob failed() {
        ExportJob job = processing();
        job.fail("disk full");
        return job;
    }
}
