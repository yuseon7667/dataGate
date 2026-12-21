package com.datagate.openapi.infra;

import com.datagate.apikey.domain.ApiKey;
import com.datagate.common.tenant.TenantContext;
import com.datagate.tenant.domain.TenantPlan;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * 요청 키의 해시로 API 키와 그 키가 가리키는 데이터셋을 찾는다 (FR-08 인증). <b>테넌트 필터(FR-03)가 꺼진 상태로 실행한다.</b>
 *
 * <p>필터가 꺼지는 이유: 인증 단계에서는 호출자의 테넌트를 아직 모른다. 키가 곧 신원이므로 TenantContext 없이
 * 모든 테넌트의 키 중에서 해시로 찾아야 한다. TenantContext가 비어 있으면 트랜잭션 매니저가 필터를 켜지 않는다.
 *
 * <p>지키는 것:
 * <ul>
 *   <li>조건은 {@code key_hash}(UNIQUE) 하나. 결과는 최대 1건이고, 원문을 모르면 찾을 수 없다</li>
 *   <li>TenantContext가 있으면 거부한다. 필터가 켜진 채 부르면 다른 테넌트 키를 못 찾아 결과가 달라지기 때문이다</li>
 *   <li>사용 가능 판정은 여기서 하지 않고 {@link ApiKey#isUsable}에 맡긴다 (재신청 판단과 같은 기준을 유지)</li>
 * </ul>
 * 데이터셋 ID는 api_key에 없어 api_application을 엔티티 조인으로 읽는다. 요금제(FR-09)는 신청 테넌트(tenant)를 조인해 같은 쿼리로 읽는다.
 * 세 엔티티 모두 읽기만 한다.
 */
@Repository
@Transactional(readOnly = true)
public class OpenApiKeyLookup {

    private final EntityManager entityManager;

    public OpenApiKeyLookup(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public Optional<KeyMatch> findByHash(String keyHash) {
        if (TenantContext.current().isPresent()) {
            throw new IllegalStateException("API 키 조회는 TenantContext 없이(테넌트 필터 꺼짐) 해야 합니다.");
        }
        List<Object[]> rows = entityManager.createQuery("""
                        select k, a.datasetId, t.plan
                          from ApiKey k
                          join ApiApplication a on a.id = k.applicationId
                          join Tenant t on t.id = k.applicantTenantId
                         where k.keyHash = :hash
                        """, Object[].class)
                .setParameter("hash", keyHash)
                .getResultList();
        return rows.stream().findFirst().map(row -> new KeyMatch((ApiKey) row[0], (Long) row[1], (TenantPlan) row[2]));
    }

    /** 해시가 일치한 키, 그 키의 활용 신청 대상 데이터셋, 신청 테넌트의 요금제(FR-09 사용량 한도). */
    public record KeyMatch(ApiKey apiKey, long datasetId, TenantPlan plan) {
    }
}
