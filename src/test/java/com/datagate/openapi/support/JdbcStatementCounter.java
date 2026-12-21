package com.datagate.openapi.support;

import com.p6spy.engine.common.StatementInformation;
import com.p6spy.engine.event.SimpleJdbcEventListener;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * DataSource를 지나는 모든 SQL 실행 수를 센다 (JPA·JdbcTemplate 모두). Hibernate Statistics(QueryCounter)는 JdbcTemplate을 세지 못해 만들었다.
 *
 * <p>p6spy(이미 의존성에 있음, 테스트에서는 로그만 꺼짐)가 DataSource를 감싸고, 이 리스너를 빈으로 등록하면 실행마다 불린다.
 * 측정하는 동안만 센다. 전역 카운터라 병렬 테스트를 켜면 다른 테스트의 쿼리가 섞인다 (지금은 순차 실행).
 */
public class JdbcStatementCounter extends SimpleJdbcEventListener {

    private final AtomicBoolean counting = new AtomicBoolean(false);
    private final AtomicInteger count = new AtomicInteger();

    @Override
    public void onAfterAnyExecute(StatementInformation statementInformation, long timeElapsedNanos, SQLException e) {
        if (counting.get()) {
            count.incrementAndGet();
        }
    }

    public <T> Counted<T> count(Supplier<T> action) {
        count.set(0);
        counting.set(true);
        try {
            T result = action.get();
            return new Counted<>(result, count.get());
        } finally {
            counting.set(false);
        }
    }

    public record Counted<T>(T result, int statements) {
    }
}
