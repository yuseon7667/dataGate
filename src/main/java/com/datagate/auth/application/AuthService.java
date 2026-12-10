package com.datagate.auth.application;

import com.datagate.auth.api.dto.SignupRequest;
import com.datagate.auth.api.dto.SignupResponse;
import com.datagate.common.error.AuthenticationFailedException;
import com.datagate.common.error.DuplicateException;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.domain.MemberStatus;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.domain.TenantStatus;
import com.datagate.tenant.infra.TenantRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
public class AuthService {

    private final TenantRepository tenantRepository;
    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    /**
     * 회원이 없을 때도 비밀번호 비교를 한 번 수행해, 응답 시간 차이로 가입 여부를 추측하지 못하게 한다.
     */
    private final String dummyPasswordHash;

    public AuthService(TenantRepository tenantRepository, MemberRepository memberRepository,
                       PasswordEncoder passwordEncoder, JwtTokenProvider jwtTokenProvider) {
        this.tenantRepository = tenantRepository;
        this.memberRepository = memberRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.dummyPasswordHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    /**
     * 테넌트를 만들고 가입자를 OWNER로 등록한다. 요금제는 FREE로 시작한다.
     * 동시에 같은 code로 가입하면 사전 검사를 통과해도 DB UNIQUE 제약에서 걸린다 (409로 응답).
     */
    @Transactional
    public SignupResponse signup(SignupRequest request) {
        String code = Tenant.normalizeCode(request.tenantCode());
        if (tenantRepository.existsByCode(code)) {
            throw new DuplicateException("이미 사용 중인 테넌트 code입니다.");
        }
        Tenant tenant = tenantRepository.save(new Tenant(request.tenantName(), code, TenantPlan.FREE));
        Member owner = memberRepository.save(new Member(
                tenant, request.email(), passwordEncoder.encode(request.password()), MemberRole.OWNER));
        return new SignupResponse(tenant.getId(), tenant.getCode(), owner.getId());
    }

    /**
     * 테넌트·회원이 모두 ACTIVE이고 비밀번호가 맞을 때만 토큰을 발급한다.
     * 실패 이유와 상관없이 같은 예외(같은 401 메시지)를 던진다.
     */
    @Transactional(readOnly = true)
    public JwtTokenProvider.IssuedToken login(String tenantCode, String email, String rawPassword) {
        Optional<Member> member = findActiveTenant(tenantCode)
                .flatMap(tenant -> findMember(tenant, email));

        String hash = member.map(Member::getPasswordHash).orElse(dummyPasswordHash);
        boolean passwordMatches = passwordEncoder.matches(rawPassword, hash);

        if (member.isEmpty() || !passwordMatches || member.get().getStatus() != MemberStatus.ACTIVE) {
            throw new AuthenticationFailedException();
        }
        return jwtTokenProvider.issue(member.get());
    }

    private Optional<Tenant> findActiveTenant(String tenantCode) {
        try {
            return tenantRepository.findByCode(Tenant.normalizeCode(tenantCode))
                    .filter(tenant -> tenant.getStatus() == TenantStatus.ACTIVE);
        } catch (IllegalArgumentException invalidFormat) {
            return Optional.empty();
        }
    }

    private Optional<Member> findMember(Tenant tenant, String email) {
        try {
            return memberRepository.findByTenantIdAndEmail(tenant.getId(), Member.normalizeEmail(email));
        } catch (IllegalArgumentException invalidFormat) {
            return Optional.empty();
        }
    }
}
