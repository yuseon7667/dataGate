package com.datagate.apikey.infra;

import com.datagate.apikey.domain.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 테넌트 필터(FR-03)가 쿼리 메서드에도 걸리도록 타입에 readOnly 트랜잭션을 건다 (ApiApplicationRepository와 같은 이유).
 * 필터 조건은 소유 테넌트 또는 신청 테넌트 ({@link ApiKey#TENANT_FILTER_CONDITION}).
 */
@Transactional(readOnly = true)
public interface ApiKeyRepository extends JpaRepository<ApiKey, Long> {

    boolean existsByApplicationId(Long applicationId);

    Optional<ApiKey> findByApplicationId(Long applicationId);

    /** 신청 목록에 키 정보를 붙일 때 한 페이지의 신청 ID를 IN으로 묶어 한 번에 읽는다 (N+1 방지). */
    List<ApiKey> findByApplicationIdIn(Collection<Long> applicationIds);

    /**
     * 만료 시각이 지난 ACTIVE 키를 EXPIRED로 한 문장에 바꾼다 (벌크 UPDATE). 정각부터 만료 ({@link ApiKey#isUsable}과 같은 기준).
     * 여러 번 실행해도 결과가 같다(이미 EXPIRED·REVOKED는 조건에서 빠짐).
     *
     * <p>엔티티를 읽지 않고 DB에서 바로 바꾸므로, 같은 영속성 컨텍스트의 ApiKey가 옛 상태로 남지 않게 실행 뒤 비운다(clearAutomatically).
     * 모든 테넌트의 키를 처리해야 하므로 TenantContext 없이(필터 꺼짐) 부른다 ({@code ApiKeyService.expireOverdue}가 확인).
     *
     * @return 바꾼 키 수
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update ApiKey k set k.status = com.datagate.apikey.domain.ApiKeyStatus.EXPIRED
             where k.status = com.datagate.apikey.domain.ApiKeyStatus.ACTIVE and k.expiresAt <= :now
            """)
    int expireOverdue(@Param("now") LocalDateTime now);
}
