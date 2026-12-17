package com.datagate.dataset.infra;

import com.datagate.dataset.domain.Dataset;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 테넌트 필터(FR-03)는 트랜잭션이 시작되거나 참여할 때 켜진다. 인터페이스에 선언한 쿼리 메서드는 Spring Data가
 * 트랜잭션을 걸지 않아 서비스 트랜잭션 밖에서 부르면 필터가 꺼진 채 실행되므로, 타입에 readOnly 트랜잭션을 건다.
 */
@Transactional(readOnly = true)
public interface DatasetRepository extends JpaRepository<Dataset, Long> {

    /**
     * 같은 테넌트 안 이름 중복 확인. name은 {@link Dataset#normalizeName}으로 정규화한 값을 넘긴다.
     * 대소문자 무시는 DB collation(utf8mb4_unicode_ci)이 처리한다.
     * tenantId 조건을 직접 걸므로 테넌트 필터(FR-03) 전에도 다른 테넌트 데이터를 보지 않는다.
     */
    boolean existsByTenantIdAndName(Long tenantId, String name);

    /**
     * 현재 테넌트(TenantContext)의 데이터셋만 찾는다. 다른 테넌트의 데이터셋이면 비어 있다(호출 쪽에서 404).
     *
     * <p>tenantId 조건을 직접 걸지 않고 테넌트 필터(FR-03)에 맡긴다. 직접 조건이 있으면 필터가 고장 나도 격리 테스트가 통과해
     * 필터를 검증할 수 없다. findById(em.find)는 필터가 걸리지 않아 쓰지 않고, 필터가 걸리는 JPQL로 조회한다.
     */
    @Query("select d from Dataset d where d.id = :id")
    Optional<Dataset> findVisibleById(@Param("id") Long id);

    /**
     * 현재 테넌트(TenantContext)의 데이터셋 한 페이지 (NFR-02). tenantId 조건 없이 테넌트 필터(FR-03)에 맡긴다. count 쿼리도 필터가 걸린다.
     *
     * <p>컬럼은 fetch join하지 않고, 접근할 때 default_batch_fetch_size로 페이지의 데이터셋 id를 IN으로 묶어 한 번에 읽는다
     * (목록 + count + 컬럼 IN = 쿼리 3개, 데이터셋 수와 무관).
     * 컬렉션 fetch join + 페이징은 Hibernate 7.4 + MySQL에서 LIMIT을 서브쿼리로 내려 DB 페이징이 되지만,
     * inner join이라 컬럼 없는 DRAFT가 빠지고, 조건(정렬 등)에 따라 메모리 페이징으로 바뀐다
     * (fail_on_pagination_over_collection_fetch로 예외. DatasetListFetchStrategyTest).
     */
    @Query(value = "select d from Dataset d", countQuery = "select count(d) from Dataset d")
    Page<Dataset> findVisible(Pageable pageable);
}
