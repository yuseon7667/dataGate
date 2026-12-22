package com.datagate.usage.infra;

import com.datagate.usage.domain.UsageDaily;
import com.datagate.usage.domain.UsageDailyId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 사용량 조회 (FR-10). 테넌트 필터(FR-03)가 쿼리 메서드에도 걸리도록 타입에 readOnly 트랜잭션을 건다.
 * 필터 조건은 소유 테넌트 또는 신청 테넌트 ({@link UsageDaily#TENANT_FILTER_CONDITION}).
 */
@Transactional(readOnly = true)
public interface UsageDailyRepository extends JpaRepository<UsageDaily, UsageDailyId> {

    /** PK (api_key_id, usage_date) 범위로 읽는다. */
    List<UsageDaily> findByApiKeyIdAndUsageDateBetweenOrderByUsageDateAsc(Long apiKeyId, LocalDate from, LocalDate to);

    /**
     * 신청의 API 키 ID. ApiKey의 테넌트 필터가 걸린 JPQL이라 제3 테넌트에는 없는 것처럼 보인다.
     * apikey 코드를 바꾸지 않으려고 여기에 둔다 (엔티티를 읽기만 함).
     */
    @Query("select k.id from ApiKey k where k.applicationId = :applicationId")
    Optional<Long> findVisibleApiKeyId(@Param("applicationId") Long applicationId);
}
