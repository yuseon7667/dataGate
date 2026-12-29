package com.datagate.export.api.dto;

import com.datagate.export.domain.ExportFormat;
import com.datagate.export.domain.ExportJob;
import com.datagate.export.domain.ExportJobStatus;

import java.time.LocalDateTime;

/**
 * 다운로드 작업 상태. 파일 경로와 실패 원인은 서버 내부 정보라 넣지 않는다.
 *
 * @param datasetVersion 파일을 만든 시점의 데이터셋 버전. 완료 전에는 null
 * @param expiresAt      파일 보관 기한. 완료 전에는 null
 */
public record ExportJobResponse(long jobId, long datasetId, ExportFormat format, ExportJobStatus status,
                                Integer datasetVersion, LocalDateTime createdAt, LocalDateTime startedAt,
                                LocalDateTime completedAt, LocalDateTime expiresAt) {

    public static ExportJobResponse from(ExportJob job) {
        return new ExportJobResponse(job.getId(), job.getDatasetId(), job.getFileFormat(), job.getStatus(),
                job.getDatasetVersion(), job.getCreatedAt(), job.getStartedAt(), job.getCompletedAt(), job.getExpiresAt());
    }
}
