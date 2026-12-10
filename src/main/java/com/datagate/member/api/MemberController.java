package com.datagate.member.api;

import com.datagate.common.config.JwtConfig;
import com.datagate.member.api.dto.MemberCreateRequest;
import com.datagate.member.api.dto.MemberCreateResponse;
import com.datagate.member.application.MemberService;
import com.datagate.member.domain.MemberRole;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 관리 (FR-02). 회원 목록·단건 조회는 테넌트 필터(FR-03, 12/17) 적용 후에 추가한다.
 */
@RestController
@RequestMapping("/api/members")
public class MemberController {

    private final MemberService memberService;

    public MemberController(MemberService memberService) {
        this.memberService = memberService;
    }

    /**
     * 요청자의 테넌트에 회원을 추가한다.
     * 1차: VIEWER는 여기서 403 (@PreAuthorize). 2차: 줄 수 있는 역할인지는 MemberRole.canGrant로 확인.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
    public MemberCreateResponse create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody MemberCreateRequest request) {
        Long tenantId = jwt.<Number>getClaim(JwtConfig.TENANT_ID_CLAIM).longValue();
        MemberRole actorRole = MemberRole.valueOf(jwt.getClaimAsString(JwtConfig.ROLE_CLAIM));
        return MemberCreateResponse.from(
                memberService.create(tenantId, actorRole, request.email(), request.password(), request.role()));
    }
}
