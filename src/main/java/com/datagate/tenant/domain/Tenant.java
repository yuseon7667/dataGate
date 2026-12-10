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

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 고객사(테넌트). 회원과 데이터셋 소유의 기준이 된다.
 * 상태는 setter로 바꾸지 않는다. 상태 전이 규칙이 정해지면 도메인 메서드로 추가한다.
 */
@Entity
@Table(name = "tenant")
public class Tenant extends BaseTimeEntity {

    static final int NAME_MAX_LENGTH = 100;
    public static final int CODE_MIN_LENGTH = 3;
    public static final int CODE_MAX_LENGTH = 30;
    private static final Pattern CODE_PATTERN =
            Pattern.compile("^[a-z0-9](?:[a-z0-9-]{" + (CODE_MIN_LENGTH - 2) + "," + (CODE_MAX_LENGTH - 2) + "})[a-z0-9]$");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false, length = NAME_MAX_LENGTH)
    private String name;

    // 로그인 때 테넌트를 특정하는 고유 식별자 (예: acme). 바꾸지 않는다.
    @Column(name = "code", nullable = false, length = CODE_MAX_LENGTH, unique = true, updatable = false)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "plan", nullable = false, length = 30)
    private TenantPlan plan;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TenantStatus status;

    protected Tenant() {
    }

    public Tenant(String name, String code, TenantPlan plan) {
        this.name = requireName(name);
        this.code = normalizeCode(code);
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

    /**
     * 앞뒤 공백을 없애고 소문자로 바꾼 뒤 형식을 검증한다. 조회할 때도 이 메서드로 정규화한 값을 넘긴다.
     * 형식: 영문 소문자·숫자·하이픈, 3~30자, 하이픈으로 시작하거나 끝나지 않음.
     */
    public static String normalizeCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("테넌트 code는 필수입니다.");
        }
        String normalized = code.strip().toLowerCase(Locale.ROOT);
        if (!CODE_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "테넌트 code는 영문 소문자·숫자·하이픈 " + CODE_MIN_LENGTH + "~" + CODE_MAX_LENGTH + "자여야 하고, 하이픈으로 시작하거나 끝날 수 없습니다.");
        }
        return normalized;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getCode() {
        return code;
    }

    public TenantPlan getPlan() {
        return plan;
    }

    public TenantStatus getStatus() {
        return status;
    }
}
