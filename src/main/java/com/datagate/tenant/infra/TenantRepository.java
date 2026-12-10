package com.datagate.tenant.infra;

import com.datagate.tenant.domain.Tenant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TenantRepository extends JpaRepository<Tenant, Long> {

    /**
     * code는 {@link Tenant#normalizeCode(String)}로 정규화한 값을 넘긴다.
     */
    Optional<Tenant> findByCode(String code);

    boolean existsByCode(String code);
}
