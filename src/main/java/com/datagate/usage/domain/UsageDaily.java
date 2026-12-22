package com.datagate.usage.domain;

import com.datagate.common.tenant.TenantFilters;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.Immutable;

import java.time.LocalDate;

/**
 * API 키별 일일 사용량 (FR-10). 값은 그날 허용된 Open API 호출 수(FR-09 Redis 카운터와 같은 값).
 *
 * <p><b>조회 전용 엔티티</b>({@code @Immutable}): 쓰기는 집계 배치가 JdbcTemplate upsert로 한다({@code JdbcUsageDailyStore}).
 * JPA로는 테넌트 필터가 걸린 조회만 한다.
 *
 * <p><b>테넌트 필터</b>: api_key와 같이 소유 테넌트·신청 테넌트 두 컬럼으로 거른다 (비정규화 컬럼, ERD에 없음).
 */
@Entity
@Table(name = "usage_daily")
@IdClass(UsageDailyId.class)
@Immutable
@Filter(name = TenantFilters.NAME, condition = UsageDaily.TENANT_FILTER_CONDITION)
public class UsageDaily {

    /** 소유 테넌트 또는 신청 테넌트면 보인다 (ApiKey와 같은 조건). */
    public static final String TENANT_FILTER_CONDITION =
            ":" + TenantFilters.PARAM + " in (owner_tenant_id, applicant_tenant_id)";

    @Id
    @Column(name = "api_key_id")
    private Long apiKeyId;

    @Id
    @Column(name = "usage_date")
    private LocalDate usageDate;

    @Column(name = "owner_tenant_id", nullable = false)
    private Long ownerTenantId;

    @Column(name = "applicant_tenant_id", nullable = false)
    private Long applicantTenantId;

    @Column(name = "call_count", nullable = false)
    private long callCount;

    protected UsageDaily() {
    }

    public Long getApiKeyId() {
        return apiKeyId;
    }

    public LocalDate getUsageDate() {
        return usageDate;
    }

    public Long getOwnerTenantId() {
        return ownerTenantId;
    }

    public Long getApplicantTenantId() {
        return applicantTenantId;
    }

    public long getCallCount() {
        return callCount;
    }
}
