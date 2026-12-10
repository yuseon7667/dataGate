package com.datagate.member.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.domain.MemberStatus;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.domain.TenantStatus;
import com.datagate.tenant.infra.TenantRepository;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V1 스키마(Flyway)와 엔티티 매핑이 실제 MySQL에서 맞는지, DB 제약조건이 동작하는지 확인한다.
 * 각 테스트는 @Transactional로 끝나면 롤백된다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class MemberRepositoryTest {

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuv";

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    EntityManager em;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant tenantA;
    private Tenant tenantB;

    @BeforeEach
    void setUp() {
        tenantA = tenantRepository.save(new Tenant("테넌트A", "tenant-a", TenantPlan.FREE));
        tenantB = tenantRepository.save(new Tenant("테넌트B", "tenant-b", TenantPlan.PRO));
    }

    @Test
    @DisplayName("저장하면 생성·수정 일시가 자동으로 채워지고, enum은 문자열로 저장된다")
    void saveAndAuditing() {
        Member saved = memberRepository.saveAndFlush(new Member(tenantA, "a@d.io", HASH, MemberRole.OWNER));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();
        assertThat(tenantA.getCreatedAt()).isNotNull();

        String role = jdbcTemplate.queryForObject("SELECT role FROM member WHERE id = ?", String.class, saved.getId());
        String status = jdbcTemplate.queryForObject("SELECT status FROM member WHERE id = ?", String.class, saved.getId());
        assertThat(role).isEqualTo("OWNER");
        assertThat(status).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("테넌트 ID와 정규화한 이메일로 회원을 찾는다")
    void findByTenantIdAndEmail() {
        memberRepository.saveAndFlush(new Member(tenantA, "User@D.io", HASH, MemberRole.ADMIN));
        em.clear();

        Member found = memberRepository.findByTenantIdAndEmail(tenantA.getId(), Member.normalizeEmail(" USER@d.io"))
                .orElseThrow();

        assertThat(found.getEmail()).isEqualTo("user@d.io");
        assertThat(found.getRole()).isEqualTo(MemberRole.ADMIN);
        assertThat(found.getStatus()).isEqualTo(MemberStatus.ACTIVE);
    }

    @Test
    @DisplayName("다른 테넌트의 ID로는 같은 이메일 회원을 찾지 못한다")
    void notFoundInOtherTenant() {
        memberRepository.saveAndFlush(new Member(tenantA, "a@d.io", HASH, MemberRole.OWNER));

        assertThat(memberRepository.findByTenantIdAndEmail(tenantB.getId(), "a@d.io")).isEmpty();
    }

    @Test
    @DisplayName("같은 테넌트에 같은 이메일로 두 번 가입하면 UNIQUE 제약에 걸린다")
    void duplicateEmailInSameTenant() {
        memberRepository.saveAndFlush(new Member(tenantA, "a@d.io", HASH, MemberRole.OWNER));

        assertThatThrownBy(() -> memberRepository.saveAndFlush(new Member(tenantA, "A@D.IO", HASH, MemberRole.VIEWER)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("다른 테넌트에서는 같은 이메일을 쓸 수 있다")
    void sameEmailInOtherTenant() {
        memberRepository.saveAndFlush(new Member(tenantA, "a@d.io", HASH, MemberRole.OWNER));
        memberRepository.saveAndFlush(new Member(tenantB, "a@d.io", HASH, MemberRole.OWNER));

        assertThat(memberRepository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("회원을 조회할 때 테넌트는 지연 로딩된다")
    void tenantIsLazy() {
        Member saved = memberRepository.saveAndFlush(new Member(tenantA, "a@d.io", HASH, MemberRole.OWNER));
        em.clear();

        Member found = memberRepository.findById(saved.getId()).orElseThrow();

        assertThat(Hibernate.isInitialized(found.getTenant())).isFalse();
        assertThat(found.getTenant().getStatus()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(Hibernate.isInitialized(found.getTenant())).isTrue();
    }

    @Test
    @DisplayName("존재하지 않는 테넌트를 가리키면 FK 제약에 걸린다")
    void foreignKeyToTenant() {
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO member (tenant_id, email, password_hash, role, created_at, updated_at) "
                        + "VALUES (?, 'x@d.io', 'h', 'VIEWER', NOW(), NOW())", -1L))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("status를 생략하고 넣으면 DB 기본값 ACTIVE가 들어간다")
    void statusDefaultsToActive() {
        jdbcTemplate.update(
                "INSERT INTO member (tenant_id, email, password_hash, role, created_at, updated_at) "
                        + "VALUES (?, 'raw@d.io', 'h', 'VIEWER', NOW(), NOW())", tenantA.getId());

        String status = jdbcTemplate.queryForObject(
                "SELECT status FROM member WHERE email = 'raw@d.io'", String.class);
        assertThat(status).isEqualTo("ACTIVE");
    }
}
