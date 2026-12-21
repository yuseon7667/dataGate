package com.datagate.apiapplication.infra;

import com.datagate.apiapplication.domain.ApiApplication;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 테넌트 필터(FR-03)는 트랜잭션이 시작되거나 참여할 때 켜진다. 인터페이스에 선언한 쿼리 메서드는 Spring Data가
 * 트랜잭션을 걸지 않아 서비스 트랜잭션 밖에서 부르면 필터가 꺼진 채 실행되므로, 타입에 readOnly 트랜잭션을 건다.
 *
 * <p>필터 조건은 "소유 테넌트 또는 신청 테넌트"다 ({@link ApiApplication#TENANT_FILTER_CONDITION}).
 * 아래 목록 쿼리의 직접 조건은 그중 어느 쪽 목록인지 고르는 것이고, 격리는 필터가 맡는다.
 */
@Transactional(readOnly = true)
public interface ApiApplicationRepository extends JpaRepository<ApiApplication, Long> {

    /**
     * 현재 테넌트가 소유 테넌트이거나 신청 테넌트인 신청만 찾는다. 제3 테넌트면 비어 있다(호출 쪽에서 404).
     * findById(em.find)는 필터가 걸리지 않아 쓰지 않는다.
     */
    @Query("select a from ApiApplication a where a.id = :id")
    Optional<ApiApplication> findVisibleById(@Param("id") Long id);

    /**
     * 재신청을 막는 "진행 중"인 신청 수 (재신청 규칙 표). 같은 신청자·같은 데이터셋에서 다음 중 하나면 진행 중이다.
     * <ul>
     *   <li>REQUESTED (심사 대기)</li>
     *   <li>APPROVED이고 쓸 수 없는 키가 없음 = 키를 아직 안 받았거나, 받은 키가 ACTIVE이고 만료 전</li>
     * </ul>
     * APPROVED라도 키가 만료(expires_at ≤ now, 상태값과 무관)됐거나 폐기·EXPIRED면 진행 중이 아니다 → 새 신청 가능.
     * 만료 판단은 {@link com.datagate.apikey.domain.ApiKey#isUsable}과 같은 기준이다 (정각부터 만료).
     */
    @Query("""
            select count(a) from ApiApplication a
             where a.datasetId = :datasetId and a.applicantId = :applicantId
               and (a.status = com.datagate.apiapplication.domain.ApplicationStatus.REQUESTED
                    or (a.status = com.datagate.apiapplication.domain.ApplicationStatus.APPROVED
                        and not exists (select k.id from ApiKey k
                                         where k.applicationId = a.id
                                           and (k.status <> com.datagate.apikey.domain.ApiKeyStatus.ACTIVE
                                                or k.expiresAt <= :now))))
            """)
    long countInProgress(@Param("datasetId") Long datasetId, @Param("applicantId") Long applicantId,
                         @Param("now") LocalDateTime now);

    /** 회원이 낸 신청 목록. */
    Page<ApiApplication> findByApplicantId(Long applicantId, Pageable pageable);

    /** 소유 테넌트로 받은 신청 목록. */
    Page<ApiApplication> findByOwnerTenantId(Long ownerTenantId, Pageable pageable);
}
