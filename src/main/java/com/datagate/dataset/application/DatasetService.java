package com.datagate.dataset.application;

import com.datagate.common.error.DuplicateException;
import com.datagate.common.error.ForbiddenException;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantStatus;
import com.datagate.tenant.infra.TenantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DatasetService {

    private final TenantRepository tenantRepository;
    private final DatasetRepository datasetRepository;

    public DatasetService(TenantRepository tenantRepository, DatasetRepository datasetRepository) {
        this.tenantRepository = tenantRepository;
        this.datasetRepository = datasetRepository;
    }

    /**
     * 요청자의 테넌트에 DRAFT 데이터셋을 만든다. 컬럼은 CSV 업로드(12/12) 때 헤더에서 만든다.
     *
     * @param tenantId 요청자의 테넌트 (토큰에서 꺼낸 값. 요청 본문으로 받지 않는다)
     */
    @Transactional
    public Dataset create(Long tenantId, String name) {
        Tenant tenant = tenantRepository.findById(tenantId)
                .filter(t -> t.getStatus() == TenantStatus.ACTIVE)
                .orElseThrow(ForbiddenException::new);

        String normalizedName = Dataset.normalizeName(name);
        // 대소문자 무시 비교는 DB collation이 한다. 동시 요청으로 이 검사를 통과해도 UNIQUE 제약이 막는다(409).
        if (datasetRepository.existsByTenantIdAndName(tenantId, normalizedName)) {
            throw new DuplicateException("이미 이 테넌트에 같은 이름의 데이터셋이 있습니다.");
        }
        return datasetRepository.save(new Dataset(tenant, normalizedName));
    }
}
