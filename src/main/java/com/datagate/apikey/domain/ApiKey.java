package com.datagate.apikey.domain;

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
import org.hibernate.annotations.Filter;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 승인된 활용 신청에 발급한 API 키 (FR-07). 원문은 갖지 않고 SHA-256 해시와 prefix만 갖는다.
 *
 * <p><b>테넌트 필터</b>: api_application과 같이 소유 테넌트·신청 테넌트 두 컬럼으로 거른다 (비정규화 컬럼, ERD에 없음).
 * Open API 인증(FR-08)은 TenantContext 없이 key_hash로 찾으므로 그때는 필터가 꺼진다.
 *
 * <p>신청은 ID로 든다 (apikey가 apiapplication에 의존하지 않게. 의존 방향은 apiapplication → apikey).
 */
@Entity
@Table(name = "api_key")
@Filter(name = TenantFilters.NAME, condition = ApiKey.TENANT_FILTER_CONDITION)
public class ApiKey {

    /** 소유 테넌트 또는 신청 테넌트면 보인다 (ApiApplication과 같은 조건). */
    public static final String TENANT_FILTER_CONDITION =
            ":" + TenantFilters.PARAM + " in (owner_tenant_id, applicant_tenant_id)";

    /** 키 유효기간 30일 (결정 ③). */
    public static final Duration VALIDITY = Duration.ofDays(30);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "application_id", nullable = false, updatable = false)
    private Long applicationId;

    @Column(name = "owner_tenant_id", nullable = false, updatable = false)
    private Long ownerTenantId;

    @Column(name = "applicant_tenant_id", nullable = false, updatable = false)
    private Long applicantTenantId;

    @Column(name = "key_hash", nullable = false, updatable = false, length = 255)
    private String keyHash;

    @Column(name = "prefix", nullable = false, updatable = false, length = 20)
    private String prefix;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private LocalDateTime expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ApiKeyStatus status;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected ApiKey() {
    }

    /**
     * @param issuedAt 발급 시각. 만료 시각 = 발급 시각 + 30일
     */
    public ApiKey(Long applicationId, Long ownerTenantId, Long applicantTenantId,
                  String keyHash, String prefix, LocalDateTime issuedAt) {
        this.applicationId = Objects.requireNonNull(applicationId, "applicationId");
        this.ownerTenantId = Objects.requireNonNull(ownerTenantId, "ownerTenantId");
        this.applicantTenantId = Objects.requireNonNull(applicantTenantId, "applicantTenantId");
        this.keyHash = Objects.requireNonNull(keyHash, "keyHash");
        this.prefix = Objects.requireNonNull(prefix, "prefix");
        this.createdAt = Objects.requireNonNull(issuedAt, "issuedAt");
        this.expiresAt = issuedAt.plus(VALIDITY);
        this.status = ApiKeyStatus.ACTIVE;
    }

    /**
     * 지금 쓸 수 있는 키인지. ACTIVE이고 만료 시각 전이어야 한다. <b>만료 시각 정각부터는 만료</b>다.
     * 상태가 아직 ACTIVE여도(스케줄러가 EXPIRED로 바꾸기 전) 시각이 지났으면 쓸 수 없다.
     */
    public boolean isUsable(LocalDateTime now) {
        return status == ApiKeyStatus.ACTIVE && now.isBefore(expiresAt);
    }

    /**
     * ACTIVE → REVOKED (데이터 제공자가 폐기). 시각상 이미 만료됐지만 상태가 아직 ACTIVE인 키(스케줄러 전)도 폐기할 수 있다.
     * 결과는 어차피 "쓸 수 없음"이고, 관리자에게 이유를 알기 어려운 409를 주지 않기 위해서다.
     *
     * @throws InvalidStateException 409 이미 REVOKED·EXPIRED
     */
    public void revoke(LocalDateTime now) {
        if (status != ApiKeyStatus.ACTIVE) {
            throw new InvalidStateException("API 키 상태가 " + status + "라 폐기할 수 없습니다.");
        }
        this.status = ApiKeyStatus.REVOKED;
        this.revokedAt = Objects.requireNonNull(now, "now");
    }

    public Long getId() {
        return id;
    }

    public Long getApplicationId() {
        return applicationId;
    }

    public Long getOwnerTenantId() {
        return ownerTenantId;
    }

    public Long getApplicantTenantId() {
        return applicantTenantId;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public String getPrefix() {
        return prefix;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    public ApiKeyStatus getStatus() {
        return status;
    }

    public LocalDateTime getRevokedAt() {
        return revokedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "ApiKey[id=" + id + ", applicationId=" + applicationId + ", prefix=" + prefix + ", status=" + status + "]";
    }
}
