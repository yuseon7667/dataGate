package com.datagate.export.infra;

import com.datagate.export.domain.ExportJob;
import com.datagate.export.domain.ExportJobStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 다운로드 작업 저장소. 테넌트 필터가 없으므로({@link ExportJob} 참고) <b>이용자 요청에서는 {@code findById}를 쓰지 않고</b>
 * API 키 조건이 있는 메서드만 쓴다.
 */
public interface ExportJobRepository extends JpaRepository<ExportJob, Long> {

    Optional<ExportJob> findByIdAndApiKeyId(Long id, Long apiKeyId);

    Optional<ExportJob> findByApiKeyIdAndIdempotencyKey(Long apiKeyId, String idempotencyKey);

    /**
     * API 키 행을 트랜잭션이 끝날 때까지 잠근다. 같은 키의 다운로드 요청을 한 줄로 세우는 용도다.
     * 네이티브 쿼리라 api_key의 테넌트 필터를 거치지 않는다. Open API에는 TenantContext가 없고, 인증된 자기 키의 id만 넘긴다.
     */
    @Query(value = "SELECT id FROM api_key WHERE id = :apiKeyId FOR UPDATE", nativeQuery = true)
    Long lockApiKey(@Param("apiKeyId") long apiKeyId);

    /** 디스크를 차지하고 있거나 곧 차지할 작업 수: 대기·처리 중 + 보관 기간이 남은 완료. */
    @Query("""
            select count(j) from ExportJob j
             where j.apiKeyId = :apiKeyId
               and (j.status in (ExportJobStatus.PENDING, ExportJobStatus.PROCESSING)
                    or (j.status = ExportJobStatus.COMPLETED and j.expiresAt > :now))
            """)
    long countActive(@Param("apiKeyId") long apiKeyId, @Param("now") LocalDateTime now);

    /** 파일 정리 전용: 보관 기한이 됐는데 파일이 아직 남은 작업. */
    List<ExportJob> findByStatusAndFilePathIsNotNullAndExpiresAtLessThanEqual(ExportJobStatus status, LocalDateTime now);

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
