package com.datagate.export.infra;

import com.datagate.export.domain.ExportJob;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 다운로드 작업 저장소. 테넌트 필터가 없으므로({@link ExportJob} 참고) <b>이용자 요청에서는 {@code findById}를 쓰지 않고</b>
 * API 키 조건이 있는 메서드만 쓴다.
 */
public interface ExportJobRepository extends JpaRepository<ExportJob, Long> {

    Optional<ExportJob> findByIdAndApiKeyId(Long id, Long apiKeyId);

    Optional<ExportJob> findByApiKeyIdAndIdempotencyKey(Long apiKeyId, String idempotencyKey);
}
