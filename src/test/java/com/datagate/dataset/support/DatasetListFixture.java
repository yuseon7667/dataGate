package com.datagate.dataset.support;

import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * 목록·N+1 테스트(NFR-02)용 데이터. @Transactional 없이 실제로 커밋해 두고, 끝나면 {@link #cleanUp()}으로 지운다.
 *
 * <p>커밋하는 이유: 같은 영속성 컨텍스트에 방금 저장한 엔티티가 남아 있으면 목록 조회가 그 객체를 재사용해 컬럼 쿼리가 나가지 않는다.
 * 그러면 쿼리 수가 실제 요청보다 적게 세어진다.
 */
public class DatasetListFixture {

    private final TenantRepository tenantRepository;
    private final DatasetRepository datasetRepository;
    private final JdbcTemplate jdbcTemplate;
    private final List<Long> tenantIds = new ArrayList<>();

    public DatasetListFixture(TenantRepository tenantRepository, DatasetRepository datasetRepository,
                              JdbcTemplate jdbcTemplate) {
        this.tenantRepository = tenantRepository;
        this.datasetRepository = datasetRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Tenant tenant(String code) {
        Tenant tenant = tenantRepository.save(new Tenant("목록 테스트 " + code, code, TenantPlan.FREE));
        tenantIds.add(tenant.getId());
        return tenant;
    }

    /**
     * 데이터셋 count개를 만든다. 각각 컬럼 columnsEach개. 컬럼은 ordinal_position 역순으로 추가해
     * 조회 결과가 @OrderBy로 정렬되는지 확인할 수 있게 한다. 저장 순서대로 id가 커진다.
     */
    public List<Dataset> datasets(Tenant tenant, String prefix, int count, int columnsEach) {
        List<Dataset> datasets = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            Dataset dataset = new Dataset(tenant, prefix + "-" + i);
            for (int pos = columnsEach; pos >= 1; pos--) {
                dataset.addColumn("컬럼" + pos, "col_" + pos, ColumnDataType.STRING, pos);
            }
            datasets.add(dataset);
        }
        return datasetRepository.saveAll(datasets);
    }

    public void cleanUp() {
        for (Long tenantId : tenantIds) {
            jdbcTemplate.update("DELETE c FROM dataset_column c JOIN dataset d ON d.id = c.dataset_id WHERE d.tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", tenantId);
        }
        tenantIds.clear();
    }
}
