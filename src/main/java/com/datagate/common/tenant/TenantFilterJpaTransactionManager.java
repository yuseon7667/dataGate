package com.datagate.common.tenant;

import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 트랜잭션 경계마다 테넌트 필터를 TenantContext에 맞춘다 (있으면 켜고, 없으면 끈다).
 *
 * <p>Hibernate Filter는 세션(EntityManager) 단위로 켠다. open-in-view가 꺼져 있어 세션은 트랜잭션 시작 때 생기므로
 * {@link #doBegin} 직후에 켠다. 이미 진행 중인 트랜잭션에 참여할 때는 doBegin이 불리지 않으므로
 * {@link #doGetTransaction}(새 트랜잭션·참여 모두 처음에 불린다)에서도 맞춘다.
 * 테스트의 @Transactional처럼 TenantContext가 정해지기 전에 시작된 트랜잭션에 서비스가 참여하는 경우를 위한 것이다.
 *
 * <p>TenantContext가 비면 끄는 이유: 가입·로그인은 인증 전에 Member를 찾는다. 인증된 요청은
 * {@link TenantContextFilter}가 반드시 채우고, 테넌트 소유 데이터를 다루는 서비스는 {@link TenantContext#require()}로 확인한다.
 */
public class TenantFilterJpaTransactionManager extends JpaTransactionManager {

    @Override
    protected Object doGetTransaction() {
        Object transaction = super.doGetTransaction();
        if (TransactionSynchronizationManager.getResource(obtainEntityManagerFactory()) instanceof EntityManagerHolder holder) {
            syncTenantFilter(holder.getEntityManager());
        }
        return transaction;
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        super.doBegin(transaction, definition);
        // super.doBegin이 이 트랜잭션의 EntityManager를 스레드에 묶어 둔다
        EntityManagerHolder holder = (EntityManagerHolder) TransactionSynchronizationManager.getResource(obtainEntityManagerFactory());
        syncTenantFilter(holder.getEntityManager());
    }

    static void syncTenantFilter(EntityManager em) {
        Session session = em.unwrap(Session.class);
        TenantContext.current().ifPresentOrElse(
                tenantId -> session.enableFilter(TenantFilters.NAME).setParameter(TenantFilters.PARAM, tenantId),
                () -> session.disableFilter(TenantFilters.NAME));
    }
}
