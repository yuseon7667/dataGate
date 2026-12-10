package com.datagate.tenant.domain;

import com.datagate.common.common.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 고객사(테넌트). 회원과 데이터셋 소유의 기준이 된다.
 * 상태는 setter로 바꾸지 않는다. 상태 전이 규칙이 정해지면 도메인 메서드로 추가한다.
 */
@Entity
@Table(name = "tenant")
public class Tenant extends BaseTimeEntity {

    static final int NAME_MAX_LENGTH = 100;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false, length = NAME_MAX_LENGTH)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "plan", nullable = false, length = 30)
    private TenantPlan plan;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TenantStatus status;

    protected Tenant() {
    }

    public Tenant(String name, TenantPlan plan) {
        this.name = requireName(name);
        if (plan == null) {
            throw new IllegalArgumentException("테넌트 요금제는 필수입니다.");
        }
        this.plan = plan;
        this.status = TenantStatus.ACTIVE;
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("테넌트 이름은 필수입니다.");
        }
        String trimmed = name.strip();
        if (trimmed.length() > NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("테넌트 이름은 " + NAME_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return trimmed;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public TenantPlan getPlan() {
        return plan;
    }

    public TenantStatus getStatus() {
        return status;
    }
}
