package com.datagate.apiapplication.api.dto;

import com.datagate.apiapplication.application.ApplicationView;
import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.apiapplication.domain.ApplicationStatus;
import com.datagate.apikey.domain.ApiKey;
import com.datagate.apikey.domain.ApiKeyStatus;

import java.time.LocalDateTime;

/**
 * 활용 신청 한 건. 데이터셋 이름은 넣지 않는다: 신청 테넌트에는 Dataset 필터가 걸려 join으로 이름을 가져올 수 없다
 * (결정 C, ApiApplicationFilterLearningTest L3). 이름은 카탈로그에서 datasetId로 찾는다.
 *
 * <p>apiKey는 발급된 키의 식별 정보(prefix·상태·만료)뿐이고 원문은 없다. 원문은 발급 응답에서 한 번만 준다.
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
        LocalDateTime createdAt,
        KeySummary apiKey
) {

    /** 발급된 키 요약. 아직 발급 전이면 응답의 apiKey가 null이다. */
    public record KeySummary(String prefix, ApiKeyStatus status, LocalDateTime expiresAt) {

        static KeySummary from(ApiKey key) {
            return key == null ? null : new KeySummary(key.getPrefix(), key.getStatus(), key.getExpiresAt());
        }
    }

    /** 신청·승인·반려 응답. 이 시점에는 키가 없다. */
    public static ApplicationResponse from(ApiApplication a) {
        return of(a, null);
    }

    public static ApplicationResponse from(ApplicationView view) {
        return of(view.application(), view.apiKey());
    }

    private static ApplicationResponse of(ApiApplication a, ApiKey key) {
        return new ApplicationResponse(a.getId(), a.getDatasetId(), a.getOwnerTenantId(), a.getApplicantId(),
                a.getApplicantTenantId(), a.getStatus(), a.getReason(), a.getRejectReason(), a.getReviewedBy(),
                a.getReviewedAt(), a.getCreatedAt(), KeySummary.from(key));
    }
}
