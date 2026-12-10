package com.datagate.member.infra;

import com.datagate.member.domain.Member;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MemberRepository extends JpaRepository<Member, Long> {

    /**
     * 로그인용 조회. email은 {@link Member#normalizeEmail(String)}로 정규화한 값을 넘긴다.
     */
    Optional<Member> findByTenantIdAndEmail(Long tenantId, String email);

    /**
     * 같은 테넌트 안 이메일 중복 확인. email은 정규화한 값을 넘긴다.
     * tenantId 조건을 직접 걸므로 테넌트 필터(FR-03) 전에도 다른 테넌트 데이터를 보지 않는다.
     */
    boolean existsByTenantIdAndEmail(Long tenantId, String email);
}
