package com.datagate.dataset.infra;

import com.datagate.dataset.domain.Dataset;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DatasetRepository extends JpaRepository<Dataset, Long> {

    /**
     * 같은 테넌트 안 이름 중복 확인. name은 {@link Dataset#normalizeName}으로 정규화한 값을 넘긴다.
     * 대소문자 무시는 DB collation(utf8mb4_unicode_ci)이 처리한다.
     * tenantId 조건을 직접 걸므로 테넌트 필터(FR-03) 전에도 다른 테넌트 데이터를 보지 않는다.
     */
    boolean existsByTenantIdAndName(Long tenantId, String name);
}
