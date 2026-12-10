package com.datagate.member.domain;

/**
 * 테넌트 안의 회원 권한 (FR-02).
 *
 * <pre>
 * 요청자 \ 부여할 역할 | OWNER | ADMIN | VIEWER
 * OWNER                |   X   |   O   |   O
 * ADMIN                |   X   |   X   |   O
 * VIEWER               |   X   |   X   |   X
 * </pre>
 * OWNER는 회원가입 때만 생긴다 (테넌트당 1명).
 */
public enum MemberRole {
    OWNER,
    ADMIN,
    VIEWER;

    /** 회원을 추가할 수 있는 역할인지. */
    public boolean canManageMembers() {
        return this == OWNER || this == ADMIN;
    }

    /** 이 역할의 회원이 target 역할을 다른 회원에게 줄 수 있는지. */
    public boolean canGrant(MemberRole target) {
        if (target == null || target == OWNER) {
            return false;
        }
        return switch (this) {
            case OWNER -> true;                 // ADMIN, VIEWER
            case ADMIN -> target == VIEWER;
            case VIEWER -> false;
        };
    }
}
