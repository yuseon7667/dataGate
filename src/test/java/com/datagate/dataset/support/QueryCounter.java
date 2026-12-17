package com.datagate.dataset.support;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;

import java.util.function.Supplier;

/**
 * Hibernate Statistics로 실행한 JDBC 문장 수를 센다 (NFR-02 쿼리 수 검증).
 *
 * <p>Statistics는 Hibernate에 들어 있는 통계 기능이라 라이브러리나 설정 파일을 바꾸지 않고, 측정하는 동안만 런타임에 켠다.
 * prepareStatementCount는 Hibernate가 준비한 SQL 수다(목록·count·컬렉션 로딩 모두 포함, JdbcTemplate은 제외).
 * SessionFactory 전역 카운터라 병렬 테스트를 켜면 다른 테스트의 쿼리가 섞인다 (지금은 순차 실행).
 */
public class QueryCounter {

    private final Statistics statistics;

    public QueryCounter(EntityManagerFactory entityManagerFactory) {
        this.statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    public <T> Counted<T> count(Supplier<T> action) {
        statistics.clear();
        statistics.setStatisticsEnabled(true);
        try {
            T result = action.get();
            return new Counted<>(result, statistics.getPrepareStatementCount());
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    public record Counted<T>(T result, long statements) {
    }
}
