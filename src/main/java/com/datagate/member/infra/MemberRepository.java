package com.datagate.member.infra;

import com.datagate.member.domain.Member;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface MemberRepository extends JpaRepository<Member, Long> {

    /**
     * 로그인용 조회. email은 {@link Member#normalizeEmail(String)}로 정규화한 값을 넘긴다.
     */
    Optional<Member> findByTenantIdAndEmail(Long tenantId, String email);
}
