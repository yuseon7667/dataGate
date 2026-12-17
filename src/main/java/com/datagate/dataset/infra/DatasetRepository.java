package com.datagate.dataset.infra;

import com.datagate.dataset.domain.Dataset;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DatasetRepository extends JpaRepository<Dataset, Long> {

    /**
     * 같은 테넌트 안 이름 중복 확인. name은 {@link Dataset#normalizeName}으로 정규화한 값을 넘긴다.
     * 대소문자 무시는 DB collation(utf8mb4_unicode_ci)이 처리한다.
     * tenantId 조건을 직접 걸므로 테넌트 필터(FR-03) 전에도 다른 테넌트 데이터를 보지 않는다.
     */
    boolean existsByTenantIdAndName(Long tenantId, String name);

    /**
     * 요청자 테넌트의 데이터셋만 찾는다. 다른 테넌트의 데이터셋이면 비어 있다(호출 쪽에서 404).
     * 테넌트 필터(FR-03, 12/17)가 생기기 전이라 tenantId 조건을 직접 건다. 필터 적용 후 findById로 바꿀 수 있다.
     */
    Optional<Dataset> findByIdAndTenantId(Long id, Long tenantId);
}
