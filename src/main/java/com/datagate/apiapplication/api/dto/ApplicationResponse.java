package com.datagate.apiapplication.api.dto;

import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.apiapplication.domain.ApplicationStatus;

import java.time.LocalDateTime;

/**
 * 활용 신청 한 건. 데이터셋 이름은 넣지 않는다: 신청 테넌트에는 Dataset 필터가 걸려 join으로 이름을 가져올 수 없다
 * (결정 C, ApiApplicationFilterLearningTest L3). 이름은 카탈로그에서 datasetId로 찾는다.
 */
public record ApplicationResponse(
        Long applicationId,
        Long datasetId,
        Long ownerTenantId,
        Long applicantId,
        Long applicantTenantId,
        ApplicationStatus status,
        String reason,
        String rejectReason,
        Long reviewedBy,
        LocalDateTime reviewedAt,
        LocalDateTime createdAt
) {

    public static ApplicationResponse from(ApiApplication a) {
        return new ApplicationResponse(a.getId(), a.getDatasetId(), a.getOwnerTenantId(), a.getApplicantId(),
                a.getApplicantTenantId(), a.getStatus(), a.getReason(), a.getRejectReason(), a.getReviewedBy(),
                a.getReviewedAt(), a.getCreatedAt());
    }
}
