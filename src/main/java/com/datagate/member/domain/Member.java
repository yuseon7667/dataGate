package com.datagate.member.domain;

import com.datagate.common.common.BaseTimeEntity;
import com.datagate.common.tenant.TenantFilters;
import com.datagate.tenant.domain.Tenant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.Filter;

import java.util.Locale;

/**
 * 테넌트에 소속된 회원. 이메일은 같은 테넌트 안에서만 유일하다.
 *
 * <p>테넌트 소유 엔티티라 테넌트 필터(FR-03)를 건다. 로그인은 인증 전이라 TenantContext가 비어 필터가 꺼지므로
 * tenantId 조건을 직접 건다 ({@code MemberRepository.findByTenantIdAndEmail}).
 */
@Entity
@Table(
        name = "member",
        uniqueConstraints = @UniqueConstraint(name = "uk_member_tenant_email", columnNames = {"tenant_id", "email"})
)
@Filter(name = TenantFilters.NAME, condition = TenantFilters.CONDITION)
public class Member extends BaseTimeEntity {

    static final int EMAIL_MAX_LENGTH = 255;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 단방향 N:1. Tenant 쪽에 members 컬렉션을 두지 않는다 (전체 로딩·N+1 방지).
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tenant_id", nullable = false)
    private Tenant tenant;

    @Column(name = "email", nullable = false, length = EMAIL_MAX_LENGTH)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private MemberRole role;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private MemberStatus status;

    protected Member() {
    }

    /**
     * @param passwordHash 이미 해시된 비밀번호. 원문을 넘기지 않는다 (해시는 12/9 인증 작업의 PasswordEncoder가 만든다).
     */
    public Member(Tenant tenant, String email, String passwordHash, MemberRole role) {
        if (tenant == null) {
            throw new IllegalArgumentException("회원은 반드시 테넌트에 소속되어야 합니다.");
        }
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("비밀번호 해시는 필수입니다.");
        }
        if (role == null) {
            throw new IllegalArgumentException("회원 권한은 필수입니다.");
        }
        this.tenant = tenant;
        this.email = normalizeEmail(email);
        this.passwordHash = passwordHash;
        this.role = role;
        this.status = MemberStatus.ACTIVE;
    }

    /**
     * 앞뒤 공백을 없애고 소문자로 바꾼다.
     * DB collation(utf8mb4_unicode_ci)이 대소문자를 구분하지 않으므로, 앱에서도 같은 기준으로 맞춘다.
     * 조회할 때도 이 메서드로 정규화한 값을 넘긴다.
     */
    public static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("이메일은 필수입니다.");
        }
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        if (normalized.length() > EMAIL_MAX_LENGTH) {
            throw new IllegalArgumentException("이메일은 " + EMAIL_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return normalized;
    }

    public Long getId() {
        return id;
    }

    public Tenant getTenant() {
        return tenant;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public MemberRole getRole() {
        return role;
    }

    public MemberStatus getStatus() {
        return status;
    }
}
