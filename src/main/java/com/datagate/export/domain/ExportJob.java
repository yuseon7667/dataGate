package com.datagate.export.domain;

import com.datagate.common.common.BaseTimeEntity;
import com.datagate.common.error.InvalidStateException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 비동기 다운로드 작업 (FR-11). 상태는 도메인 메서드로만 바뀐다: PENDING → PROCESSING → COMPLETED / FAILED.
 * 실패하거나 멈춘 시도는 {@link #MAX_ATTEMPTS}번까지 PENDING으로 돌아가 다시 실행된다.
 *
 * <p><b>테넌트 필터를 달지 않는다</b> (docs/handoff/export.md 결정 6). 이 작업은 API 키 이용자만 다루고, Open API 요청에는
 * TenantContext가 없어 필터를 달아도 꺼져 있다. 대신 이용자 조회는 반드시 {@code api_key_id}를 조건에 넣는다.
 *
 * <p>데이터셋과 API 키는 ID로만 든다 (다른 기능의 엔티티에 의존하지 않게).
 */
@Entity
@Table(name = "export_job")
public class ExportJob extends BaseTimeEntity {

    /** 최대 시도 횟수 (결정 3) */
    public static final int MAX_ATTEMPTS = 3;
    static final int ERROR_MESSAGE_MAX_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "dataset_id", nullable = false, updatable = false)
    private Long datasetId;

    @Column(name = "api_key_id", nullable = false, updatable = false)
    private Long apiKeyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "file_format", nullable = false, updatable = false, length = 10)
    private ExportFormat fileFormat;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ExportJobStatus status;

    /** 파일을 만든 시점의 데이터셋 버전. 완료 전에는 null */
    @Column(name = "dataset_version")
    private Integer datasetVersion;

    /** 저장 폴더({@code datagate.export.dir}) 안의 파일 이름. 응답에 내보내지 않는다 */
    @Column(name = "file_path", length = 500)
    private String filePath;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = IdempotencyKey.MAX_LENGTH)
    private String idempotencyKey;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    /** 파일 보관 기한 */
    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    /** 운영자용 실패 원인. 내부 정보가 들어갈 수 있어 응답에 내보내지 않는다 */
    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    protected ExportJob() {
    }

    public ExportJob(Long datasetId, Long apiKeyId, ExportFormat fileFormat, IdempotencyKey idempotencyKey) {
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.apiKeyId = Objects.requireNonNull(apiKeyId, "apiKeyId");
        this.fileFormat = Objects.requireNonNull(fileFormat, "fileFormat");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey").value();
        this.status = ExportJobStatus.PENDING;
        this.attemptCount = 0;
    }

    /** PENDING → PROCESSING. 시도 횟수를 1 올린다. */
    public void start(LocalDateTime now) {
        requireStatus(ExportJobStatus.PENDING, "시작");
        this.status = ExportJobStatus.PROCESSING;
        this.startedAt = Objects.requireNonNull(now, "now");
        this.attemptCount++;
    }

    /** PROCESSING → COMPLETED. */
    public void complete(int datasetVersion, String filePath, LocalDateTime now, LocalDateTime expiresAt) {
        requireStatus(ExportJobStatus.PROCESSING, "완료");
        this.filePath = Objects.requireNonNull(filePath, "filePath");
        this.completedAt = Objects.requireNonNull(now, "now");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        this.datasetVersion = datasetVersion;
        this.errorMessage = null; // 앞선 시도의 실패 원인
        this.status = ExportJobStatus.COMPLETED;
    }

    /** PROCESSING → FAILED. 다시 해도 결과가 같은 실패(데이터셋 폐기 등)에 쓴다. */
    public void fail(String errorMessage) {
        requireStatus(ExportJobStatus.PROCESSING, "실패 처리");
        this.errorMessage = truncate(errorMessage);
        this.status = ExportJobStatus.FAILED;
    }

    /** 이번 시도만 실패. 시도가 남았으면 PROCESSING → PENDING, 다 썼으면 FAILED. */
    public void failAttempt(String errorMessage) {
        if (attemptCount >= MAX_ATTEMPTS) {
            fail(errorMessage);
            return;
        }
        requireStatus(ExportJobStatus.PROCESSING, "재시도");
        this.errorMessage = truncate(errorMessage);
        this.startedAt = null;
        this.status = ExportJobStatus.PENDING;
    }

    /** 보관 기한이 됐는가. 기한 시각 정각부터 만료다. 완료 전이면 false. */
    public boolean isExpired(LocalDateTime now) {
        return status == ExportJobStatus.COMPLETED && !now.isBefore(expiresAt);
    }

    /** 만료된 파일을 지웠다고 기록한다. 상태는 COMPLETED로 남는다. */
    public void removeFile(LocalDateTime now) {
        if (!isExpired(now)) {
            throw new InvalidStateException("보관 기한이 지나지 않은 다운로드 파일은 지울 수 없습니다.");
        }
        this.filePath = null;
    }

    /** 이 시도가 아직 유효한가. 오래 걸려 다른 worker가 다시 잡았으면 시도 번호가 달라져 false다. */
    public boolean isProcessingAttempt(int attempt) {
        return status == ExportJobStatus.PROCESSING && attemptCount == attempt;
    }

    private static String truncate(String message) {
        return message == null || message.length() <= ERROR_MESSAGE_MAX_LENGTH
                ? message : message.substring(0, ERROR_MESSAGE_MAX_LENGTH);
    }

    private void requireStatus(ExportJobStatus required, String action) {
        if (status != required) {
            throw new InvalidStateException("다운로드 작업 상태가 " + status + "라 " + action + "할 수 없습니다.");
        }
    }

    public Long getId() {
        return id;
    }

    public Long getDatasetId() {
        return datasetId;
    }

    public Long getApiKeyId() {
        return apiKeyId;
    }

    public ExportFormat getFileFormat() {
        return fileFormat;
    }

    public ExportJobStatus getStatus() {
        return status;
    }

    public Integer getDatasetVersion() {
        return datasetVersion;
    }

    public String getFilePath() {
        return filePath;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public LocalDateTime getStartedAt() {
        return startedAt;
    }

    public LocalDateTime getCompletedAt() {
        return completedAt;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    public String getErrorMessage() {
        return errorMessage;
    }
}
