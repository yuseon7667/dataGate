package com.datagate.export.infra;

import com.datagate.export.domain.ExportJob;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 다운로드 작업 저장소. 테넌트 필터가 없으므로({@link ExportJob} 참고) <b>이용자 요청에서는 {@code findById}를 쓰지 않고</b>
 * API 키 조건이 있는 메서드만 쓴다.
 */
public interface ExportJobRepository extends JpaRepository<ExportJob, Long> {

    Optional<ExportJob> findByIdAndApiKeyId(Long id, Long apiKeyId);

    Optional<ExportJob> findByApiKeyIdAndIdempotencyKey(Long apiKeyId, String idempotencyKey);

    // ---------- worker 전용. 트랜잭션 안에서만 부른다 (잠금은 트랜잭션이 끝날 때 풀린다) ----------

    /** 가장 오래된 대기 작업을 잠근다. SKIP LOCKED: 다른 worker가 잠근 작업은 기다리지 않고 건너뛴다. */
    @Query(value = "SELECT * FROM export_job WHERE status = 'PENDING' ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED",
            nativeQuery = true)
    Optional<ExportJob> lockNextPending();

    /** startedBefore 이전에 시작해 아직 PROCESSING인 작업을 잠근다 (서버가 중간에 죽은 작업). */
    @Query(value = "SELECT * FROM export_job WHERE status = 'PROCESSING' AND started_at < :startedBefore"
            + " ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<ExportJob> lockNextStale(@Param("startedBefore") LocalDateTime startedBefore);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from ExportJob j where j.id = :id")
    Optional<ExportJob> lockById(@Param("id") long id);
}
