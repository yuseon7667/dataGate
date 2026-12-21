package com.datagate.apikey.infra;

import com.datagate.apikey.domain.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

/**
 * 테넌트 필터(FR-03)가 쿼리 메서드에도 걸리도록 타입에 readOnly 트랜잭션을 건다 (ApiApplicationRepository와 같은 이유).
 * 필터 조건은 소유 테넌트 또는 신청 테넌트 ({@link ApiKey#TENANT_FILTER_CONDITION}).
 */
@Transactional(readOnly = true)
public interface ApiKeyRepository extends JpaRepository<ApiKey, Long> {

    boolean existsByApplicationId(Long applicationId);

    /** 신청 목록에 키 정보를 붙일 때 한 페이지의 신청 ID를 IN으로 묶어 한 번에 읽는다 (N+1 방지). */
    List<ApiKey> findByApplicationIdIn(Collection<Long> applicationIds);
}
