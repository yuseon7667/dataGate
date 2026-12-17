package com.datagate.common.tenant;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 현재 스레드가 처리 중인 요청의 테넌트 (FR-03).
 *
 * <p>ThreadLocal은 스레드마다 따로 값을 가진다. 요청 하나를 스레드 하나가 처리하므로 tenantId를 인자로 넘기지 않아도 꺼낼 수 있다.
 * 톰캣은 스레드를 재사용하므로 반드시 비워야 한다. 안 비우면 다음 요청이 이전 테넌트로 동작한다.
 * HTTP 요청은 {@link TenantContextFilter}가 채우고 비운다. 그 밖의 스레드(worker, 테스트)는 {@link #runAs}·{@link #callAs}를 쓴다.
 *
 * <p>InheritableThreadLocal을 쓰지 않는다. 스레드 풀에서 자식 스레드로 값이 새어 다른 작업에 남을 수 있다.
 */
public final class TenantContext {

    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static Optional<Long> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /**
     * 테넌트 소유 데이터를 다루는 서비스가 부른다. 비어 있으면 필터가 꺼진 상태라 다른 테넌트 데이터가 보일 수 있으므로 진행하지 않는다.
     *
     * @throws IllegalStateException TenantContext가 비어 있음 (프로그래밍 오류, 500)
     */
    public static Long require() {
        Long tenantId = CURRENT.get();
        if (tenantId == null) {
            throw new IllegalStateException("TenantContext가 비어 있습니다. 테넌트 소유 데이터는 테넌트가 정해진 상태에서만 다룬다.");
        }
        return tenantId;
    }

    static void set(Long tenantId) {
        CURRENT.set(Objects.requireNonNull(tenantId, "tenantId"));
    }

    static void clear() {
        CURRENT.remove();
    }

    /** tenantId로 action을 실행하고, 끝나면 이전 값으로 되돌린다 (예외가 나도). */
    public static <T> T callAs(Long tenantId, Supplier<T> action) {
        Long previous = CURRENT.get();
        set(tenantId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                clear();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    public static void runAs(Long tenantId, Runnable action) {
        callAs(tenantId, () -> {
            action.run();
            return null;
        });
    }
}
