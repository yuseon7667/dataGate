package com.datagate.common.tenant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantContextTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("처음에는 비어 있고 require는 실패한다")
    void emptyByDefault() {
        assertThat(TenantContext.current()).isEmpty();
        assertThatThrownBy(TenantContext::require)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TenantContext");
    }

    @Test
    @DisplayName("callAs 안에서만 값이 보이고, 끝나면 비워진다")
    void callAs() {
        Long inside = TenantContext.callAs(7L, TenantContext::require);

        assertThat(inside).isEqualTo(7L);
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("action이 예외를 던져도 비워진다")
    void clearsOnException() {
        assertThatThrownBy(() -> TenantContext.runAs(7L, () -> {
            throw new IllegalArgumentException("boom");
        })).isInstanceOf(IllegalArgumentException.class);

        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("중첩 호출이 끝나면 바깥 값으로 돌아간다")
    void nested() {
        TenantContext.runAs(1L, () -> {
            assertThat(TenantContext.callAs(2L, TenantContext::require)).isEqualTo(2L);
            assertThat(TenantContext.require()).isEqualTo(1L);
        });
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("null tenantId는 거부한다")
    void rejectsNull() {
        assertThatThrownBy(() -> TenantContext.runAs(null, () -> { }))
                .isInstanceOf(NullPointerException.class);
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("다른 스레드에는 값이 전달되지 않는다 (InheritableThreadLocal이 아니다)")
    void notInheritedByChildThread() throws InterruptedException {
        Boolean[] childSawValue = new Boolean[1];
        TenantContext.runAs(1L, () -> {
            Thread child = new Thread(() -> childSawValue[0] = TenantContext.current().isPresent());
            child.start();
            try {
                child.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(childSawValue[0]).isFalse();
    }
}
