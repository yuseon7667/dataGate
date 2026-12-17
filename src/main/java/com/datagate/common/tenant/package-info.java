/**
 * 테넌트 데이터 격리 (FR-03): 현재 테넌트(TenantContext)와 Hibernate Filter.
 *
 * <p>@FilterDef는 전역 정의라 한 곳에만 둔다. 특정 엔티티(Dataset 등)에 두면 다른 엔티티가 그 엔티티에 묶이므로 여기 둔다.
 * 엔티티 스캔(com.datagate 아래)이 package-info도 읽는다 (TenantFilterTest가 필터 동작으로 확인).
 */
@FilterDef(
        name = TenantFilters.NAME,
        parameters = @ParamDef(name = TenantFilters.PARAM, type = Long.class)
)
package com.datagate.common.tenant;

import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;
