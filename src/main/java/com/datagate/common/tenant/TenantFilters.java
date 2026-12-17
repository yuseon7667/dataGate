package com.datagate.common.tenant;

/**
 * 테넌트 Hibernate Filter의 이름·파라미터·조건. 정의(@FilterDef)는 이 패키지의 package-info.java에 있다.
 *
 * <p>테넌트 소유 엔티티에는 {@code @Filter(name = TenantFilters.NAME, condition = TenantFilters.CONDITION)}을 단다.
 * 필터는 JPQL·Criteria·파생 쿼리(findBy...)에만 걸린다. 다음 경로에는 걸리지 않는다:
 * findById/em.find, getReferenceById, LAZY @ManyToOne 로딩, 네이티브 쿼리, JdbcTemplate.
 */
public final class TenantFilters {

    public static final String NAME = "tenantFilter";
    public static final String PARAM = "tenantId";
    public static final String CONDITION = "tenant_id = :" + PARAM;

    private TenantFilters() {
    }
}
