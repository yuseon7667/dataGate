package com.datagate.apiapplication.application;

import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.apiapplication.domain.ApplicationStatus;
import com.datagate.apiapplication.infra.ApiApplicationRepository;
import com.datagate.apiapplication.infra.PublishedDatasetQuery;
import com.datagate.apiapplication.infra.PublishedDatasetQuery.LockedDataset;
import com.datagate.common.error.BusinessException;
import com.datagate.common.error.ForbiddenException;
import com.datagate.common.error.InvalidStateException;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.DatasetStatus;
import com.datagate.dataset.infra.DatasetRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

/**
 * 활용 신청·승인·반려 (FR-06).
 *
 * <p>권한 (결정 ③): 신청은 모든 역할, 승인·반려는 데이터셋 소유 테넌트의 OWNER·ADMIN.
 * 역할은 컨트롤러 {@code @PreAuthorize}가, 소유 테넌트 여부는 여기서 확인한다.
 */
@Service
public class ApiApplicationService {

    public static final int MAX_PAGE_SIZE = 100;

    /**
     * "진행 중"인 신청 상태. 같은 신청자·같은 데이터셋에 이 상태가 있으면 재신청은 409.
     * APPROVED는 FR-06에서 일괄 진행 중으로 본다. 키 만료·폐기 뒤 재신청(201)은 FR-07에서 api_key 상태를 보고 푼다 (결정 B).
     */
    static final Set<ApplicationStatus> IN_PROGRESS = EnumSet.of(ApplicationStatus.REQUESTED, ApplicationStatus.APPROVED);

    private final ApiApplicationRepository applicationRepository;
    private final PublishedDatasetQuery publishedDatasetQuery;
    private final DatasetRepository datasetRepository;
    private final Clock clock;

    public ApiApplicationService(ApiApplicationRepository applicationRepository,
                                 PublishedDatasetQuery publishedDatasetQuery,
                                 DatasetRepository datasetRepository, Clock clock) {
        this.applicationRepository = applicationRepository;
        this.publishedDatasetQuery = publishedDatasetQuery;
        this.datasetRepository = datasetRepository;
        this.clock = clock;
    }

    /**
     * 다른 테넌트의 PUBLISHED 데이터셋에 활용 신청한다.
     *
     * <p>동시 신청 방어: 데이터셋 행을 {@code FOR UPDATE}로 잠가 같은 데이터셋 신청을 한 줄로 세운 뒤 진행 중인 신청을 확인한다.
     * 잠금이 이 트랜잭션의 <b>첫 쿼리</b>여야 한다 ({@link PublishedDatasetQuery#lockPublished} 주의 참고).
     * 잠금 전에 DB를 읽는 코드를 넣지 않는다.
     *
     * @param applicantId 요청자 회원 ID (토큰 sub)
     * @throws BusinessException 404 없거나 PUBLISHED가 아닌 데이터셋 (DRAFT·DEPRECATED 존재를 숨김)
     * @throws IllegalArgumentException 400 자기 테넌트 데이터셋
     * @throws BusinessException 409 APPLICATION_IN_PROGRESS 심사 대기 중이거나 승인된 신청이 있음
     */
    @Transactional
    public ApiApplication apply(Long datasetId, Long applicantId, String reason) {
        Long tenantId = TenantContext.require();
        LockedDataset dataset = publishedDatasetQuery.lockPublished(datasetId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "데이터셋을 찾을 수 없습니다."));

        ApiApplication application = new ApiApplication(
                dataset.datasetId(), dataset.ownerTenantId(), applicantId, tenantId, reason);

        if (applicationRepository.existsByDatasetIdAndApplicantIdAndStatusIn(datasetId, applicantId, IN_PROGRESS)) {
            throw new BusinessException(HttpStatus.CONFLICT, "APPLICATION_IN_PROGRESS",
                    "이 데이터셋에 심사 대기 중이거나 승인된 신청이 이미 있습니다.");
        }
        return applicationRepository.save(application);
    }

    /**
     * REQUESTED → APPROVED. 동시에 승인·반려하면 @Version 검사로 늦게 커밋한 쪽이 409(CONFLICT)가 된다.
     * (API 키 발급은 FR-07에서 이 트랜잭션에 붙인다.)
     *
     * @throws BusinessException 404 제3 테넌트이거나 없는 신청
     * @throws ForbiddenException 403 신청 테넌트(소유 테넌트가 아님)
     * @throws InvalidStateException 409 데이터셋이 PUBLISHED가 아님(신청 뒤 폐기됨), 이미 처리된 신청
     */
    @Transactional
    public ApiApplication approve(Long applicationId, Long reviewerId) {
        ApiApplication application = getReviewable(applicationId);
        ensureDatasetPublished(application);
        application.approve(reviewerId, LocalDateTime.now(clock));
        return application;
    }

    /**
     * REQUESTED → REJECTED. 사유는 1~500자 (앞뒤 공백 제거 후).
     *
     * @throws IllegalArgumentException 400 사유 없음·500자 초과
     * @throws BusinessException 404 제3 테넌트이거나 없는 신청
     * @throws ForbiddenException 403 신청 테넌트(소유 테넌트가 아님)
     * @throws com.datagate.common.error.InvalidStateException 409 이미 처리된 신청
     */
    @Transactional
    public ApiApplication reject(Long applicationId, Long reviewerId, String rejectReason) {
        ApiApplication application = getReviewable(applicationId);
        application.reject(reviewerId, rejectReason, LocalDateTime.now(clock));
        return application;
    }

    /** 요청자가 낸 신청 목록 (최근 순). */
    @Transactional(readOnly = true)
    public Page<ApiApplication> listMine(Long applicantId, int page, int size) {
        PageRanges.check(page, size, MAX_PAGE_SIZE);
        TenantContext.require();
        return applicationRepository.findByApplicantId(applicantId, latestFirst(page, size));
    }

    /** 현재 테넌트(소유 테넌트)로 들어온 신청 목록 (최근 순). */
    @Transactional(readOnly = true)
    public Page<ApiApplication> listReceived(int page, int size) {
        PageRanges.check(page, size, MAX_PAGE_SIZE);
        Long tenantId = TenantContext.require();
        return applicationRepository.findByOwnerTenantId(tenantId, latestFirst(page, size));
    }

    /**
     * 승인·반려할 신청을 찾는다. 필터로 안 보이면(제3 테넌트) 없는 ID와 같은 404.
     * 보이지만 소유 테넌트가 아니면(신청 테넌트가 자기 신청을 승인하려는 경우) 403. 신청 테넌트는 이 신청을 이미 볼 수 있어 존재를 숨길 이유가 없다.
     */
    private ApiApplication getReviewable(Long applicationId) {
        Long tenantId = TenantContext.require();
        ApiApplication application = applicationRepository.findVisibleById(applicationId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "활용 신청을 찾을 수 없습니다."));
        if (!application.isOwnedBy(tenantId)) {
            throw new ForbiddenException();
        }
        return application;
    }

    /**
     * 신청 뒤 데이터셋이 폐기(DEPRECATED)됐으면 승인하지 않는다. 쓸 수 없는 데이터셋에 키가 발급되는 것을 막는다.
     * 반려는 막지 않는다 (폐기된 데이터셋의 대기 신청은 관리자가 반려로 정리한다).
     *
     * <p>승인자는 소유 테넌트라(getReviewable에서 확인) 테넌트 필터를 거치는 {@code findVisibleById}로 읽을 수 있다. 필터 우회가 필요 없다.
     * 승인 직후의 폐기까지 막지는 못하므로, Open API(FR-08)는 호출 시점에 데이터셋 상태를 다시 확인해야 한다.
     */
    private void ensureDatasetPublished(ApiApplication application) {
        boolean published = datasetRepository.findVisibleById(application.getDatasetId())
                .map(dataset -> dataset.getStatus() == DatasetStatus.PUBLISHED)
                .orElse(false);
        if (!published) {
            throw new InvalidStateException("공개 중(PUBLISHED)인 데이터셋이 아니라 승인할 수 없습니다.");
        }
    }

    private static PageRequest latestFirst(int page, int size) {
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id"));
    }
}
