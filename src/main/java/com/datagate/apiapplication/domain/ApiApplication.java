package com.datagate.apiapplication.domain;

import com.datagate.common.common.BaseTimeEntity;
import com.datagate.common.error.InvalidStateException;
import com.datagate.common.tenant.TenantFilters;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.Filter;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 다른 테넌트의 PUBLISHED 데이터셋에 대한 활용 신청 (FR-06). 신청 이력은 덮어쓰지 않고, 재신청은 새 레코드로 만든다.
 *
 * <p><b>테넌트 필터</b>: 데이터셋 소유 테넌트(승인하는 쪽)와 신청 테넌트(신청하는 쪽)가 모두 봐야 하므로
 * {@code tenant_id} 하나가 아니라 두 컬럼으로 거른다. 같은 필터 이름(tenantFilter)에 엔티티별 조건을 달아
 * TenantFilterJpaTransactionManager가 켜는 필터를 그대로 쓴다 (ApiApplicationFilterLearningTest로 확인).
 *
 * <p>데이터셋·회원·테넌트는 {@code @ManyToOne} 대신 ID로 든다. 다른 테넌트의 Dataset·Member를 엔티티로 읽을 일이 없고,
 * LAZY 로딩은 필터가 걸리지 않아 실수로 다른 테넌트 데이터를 끌어올 여지가 생기기 때문이다.
 *
 * <p>동시 승인은 {@code lockVersion}(@Version)으로 막는다. 먼저 커밋한 요청만 성공하고 나머지는 409.
 */
@Entity
@Table(name = "api_application")
@Filter(name = TenantFilters.NAME, condition = ApiApplication.TENANT_FILTER_CONDITION)
public class ApiApplication extends BaseTimeEntity {

    /** 소유 테넌트 또는 신청 테넌트면 보인다. */
    public static final String TENANT_FILTER_CONDITION =
            ":" + TenantFilters.PARAM + " in (owner_tenant_id, applicant_tenant_id)";

    public static final int REJECT_REASON_MAX_LENGTH = 500;

    /** 신청 사유 최대 길이. 활용 목적 설명이라 반려 사유보다 길게 둔다. utf8mb4로 최대 4000바이트라 TEXT에 들어간다. */
    public static final int REASON_MAX_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "dataset_id", nullable = false, updatable = false)
    private Long datasetId;

    @Column(name = "owner_tenant_id", nullable = false, updatable = false)
    private Long ownerTenantId;

    @Column(name = "applicant_id", nullable = false, updatable = false)
    private Long applicantId;

    @Column(name = "applicant_tenant_id", nullable = false, updatable = false)
    private Long applicantTenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ApplicationStatus status;

    @Column(name = "reason", columnDefinition = "TEXT")
    private String reason;

    @Column(name = "reject_reason", columnDefinition = "TEXT")
    private String rejectReason;

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "reviewed_at")
    private LocalDateTime reviewedAt;

    @Version
    @Column(name = "lock_version", nullable = false)
    private Long lockVersion;

    protected ApiApplication() {
    }

    /**
     * @param reason 신청 사유 (선택). 공백뿐이면 없는 것으로 본다. 앞뒤 공백을 뺀 기준 1000자 이하
     * @throws IllegalArgumentException 400 자기 테넌트 데이터셋에 신청 (결정 A), 신청 사유 1000자 초과
     */
    public ApiApplication(Long datasetId, Long ownerTenantId, Long applicantId, Long applicantTenantId, String reason) {
        this.datasetId = Objects.requireNonNull(datasetId, "datasetId");
        this.ownerTenantId = Objects.requireNonNull(ownerTenantId, "ownerTenantId");
        this.applicantId = Objects.requireNonNull(applicantId, "applicantId");
        this.applicantTenantId = Objects.requireNonNull(applicantTenantId, "applicantTenantId");
        if (ownerTenantId.equals(applicantTenantId)) {
            // 자기 회사 데이터는 내부 API(목록·단건 조회)로 이미 볼 수 있다. 활용 신청은 다른 회사 데이터를 쓰기 위한 절차다
            throw new IllegalArgumentException("자기 테넌트의 데이터셋에는 활용 신청을 할 수 없습니다.");
        }
        this.status = ApplicationStatus.REQUESTED;
        this.reason = normalizeReason(reason);
    }

    /** 신청 사유는 선택이다. 비어 있으면 null, 아니면 앞뒤 공백을 뺀 값 (1000자 이하). */
    static String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String normalized = reason.strip();
        if (normalized.length() > REASON_MAX_LENGTH) {
            throw new IllegalArgumentException("신청 사유는 " + REASON_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return normalized;
    }

    /**
     * REQUESTED → APPROVED.
     *
     * @throws InvalidStateException 409 이미 처리된 신청
     */
    public void approve(Long reviewerId, LocalDateTime now) {
        checkTransition(ApplicationStatus.APPROVED);
        markReviewed(reviewerId, now);
        this.status = ApplicationStatus.APPROVED;
    }

    /**
     * REQUESTED → REJECTED. 신청자가 무엇을 고쳐 재신청할지 알 수 있게 사유를 남긴다.
     *
     * @param rejectReason 앞뒤 공백을 없앤 뒤 1~500자
     * @throws IllegalArgumentException 400 사유가 없거나 500자 초과
     * @throws InvalidStateException 409 이미 처리된 신청
     */
    public void reject(Long reviewerId, String rejectReason, LocalDateTime now) {
        String normalized = normalizeRejectReason(rejectReason);
        checkTransition(ApplicationStatus.REJECTED);
        markReviewed(reviewerId, now);
        this.rejectReason = normalized;
        this.status = ApplicationStatus.REJECTED;
    }

    /** 데이터셋 소유 테넌트인지. 승인·반려는 소유 테넌트만 할 수 있다. */
    public boolean isOwnedBy(Long tenantId) {
        return ownerTenantId.equals(tenantId);
    }

    static String normalizeRejectReason(String rejectReason) {
        if (rejectReason == null || rejectReason.isBlank()) {
            throw new IllegalArgumentException("반려 사유는 필수입니다.");
        }
        String normalized = rejectReason.strip();
        if (normalized.length() > REJECT_REASON_MAX_LENGTH) {
            throw new IllegalArgumentException("반려 사유는 " + REJECT_REASON_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return normalized;
    }

    private void markReviewed(Long reviewerId, LocalDateTime now) {
        this.reviewedBy = Objects.requireNonNull(reviewerId, "reviewerId");
        this.reviewedAt = Objects.requireNonNull(now, "now");
    }

    private void checkTransition(ApplicationStatus next) {
        if (!status.canTransitionTo(next)) {
            throw new InvalidStateException("활용 신청 상태를 " + status + "에서 " + next + "(으)로 바꿀 수 없습니다.");
        }
    }

    public Long getId() {
        return id;
    }

    public Long getDatasetId() {
        return datasetId;
    }

    public Long getOwnerTenantId() {
        return ownerTenantId;
    }

    public Long getApplicantId() {
        return applicantId;
    }

    public Long getApplicantTenantId() {
        return applicantTenantId;
    }

    public ApplicationStatus getStatus() {
        return status;
    }

    public String getReason() {
        return reason;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public Long getReviewedBy() {
        return reviewedBy;
    }

    public LocalDateTime getReviewedAt() {
        return reviewedAt;
    }

    public Long getLockVersion() {
        return lockVersion;
    }
}
