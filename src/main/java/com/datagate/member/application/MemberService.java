package com.datagate.member.application;

import com.datagate.common.error.DuplicateException;
import com.datagate.common.error.ForbiddenException;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantStatus;
import com.datagate.tenant.infra.TenantRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemberService {

    private final TenantRepository tenantRepository;
    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;

    public MemberService(TenantRepository tenantRepository, MemberRepository memberRepository,
                         PasswordEncoder passwordEncoder) {
        this.tenantRepository = tenantRepository;
        this.memberRepository = memberRepository;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * 요청자의 테넌트에 회원을 추가한다.
     *
     * @param tenantId  요청자의 테넌트 (토큰에서 꺼낸 값. 요청 본문으로 받지 않는다)
     * @param actorRole 요청자의 역할 (토큰에서 꺼낸 값)
     */
    @Transactional
    public Member create(Long tenantId, MemberRole actorRole, String email, String rawPassword, MemberRole role) {
        if (!actorRole.canGrant(role)) {
            throw new ForbiddenException();
        }
        Tenant tenant = tenantRepository.findById(tenantId)
                .filter(t -> t.getStatus() == TenantStatus.ACTIVE)
                .orElseThrow(ForbiddenException::new);

        String normalizedEmail = Member.normalizeEmail(email);
        if (memberRepository.existsByTenantIdAndEmail(tenantId, normalizedEmail)) {
            throw new DuplicateException("이미 이 테넌트에 등록된 이메일입니다.");
        }
        return memberRepository.save(new Member(tenant, normalizedEmail, passwordEncoder.encode(rawPassword), role));
    }
}
