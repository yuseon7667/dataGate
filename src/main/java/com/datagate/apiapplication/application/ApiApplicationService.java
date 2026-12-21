package com.datagate.apiapplication.application;

import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.apiapplication.domain.ApplicationStatus;
import com.datagate.apiapplication.infra.ApiApplicationRepository;
import com.datagate.apiapplication.infra.PublishedDatasetQuery;
import com.datagate.apiapplication.infra.PublishedDatasetQuery.LockedDataset;
import com.datagate.apikey.application.ApiKeyService;
import com.datagate.apikey.application.IssuedApiKey;
import com.datagate.apikey.domain.ApiKey;
import com.datagate.apikey.infra.ApiKeyRepository;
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
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 활용 신청·승인·반려 (FR-06), 승인된 신청의 API 키 발급 (FR-07).
 *
 * <p>권한 (결정 ③): 신청은 모든 역할, 승인·반려·키 폐기는 데이터셋 소유 테넌트의 OWNER·ADMIN, 키 발급은 신청자 본인.
 * 역할은 컨트롤러 {@code @PreAuthorize}가, 소유 테넌트 여부는 여기서 확인한다.
 */
@Service
public class ApiApplicationService {

    public static final int MAX_PAGE_SIZE = 100;

    private final ApiApplicationRepository applicationRepository;
    private final PublishedDatasetQuery publishedDatasetQuery;
    private final DatasetRepository datasetRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyService apiKeyService;
    private final Clock clock;

    public ApiApplicationService(ApiApplicationRepository applicationRepository,
                                 PublishedDatasetQuery publishedDatasetQuery,
                                 DatasetRepository datasetRepository,
                                 ApiKeyRepository apiKeyRepository,
                                 ApiKeyService apiKeyService,
                                 Clock clock) {
        this.applicationRepository = applicationRepository;
        this.publishedDatasetQuery = publishedDatasetQuery;
        this.datasetRepository = datasetRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.apiKeyService = apiKeyService;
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
     * @throws BusinessException 409 APPLICATION_IN_PROGRESS 심사 대기 중이거나, 승인됐고 키를 아직 안 받았거나 키가 사용 가능
     */
    @Transactional
    public ApiApplication apply(Long datasetId, Long applicantId, String reason) {
        Long tenantId = TenantContext.require();
        LockedDataset dataset = publishedDatasetQuery.lockPublished(datasetId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "데이터셋을 찾을 수 없습니다."));

        ApiApplication application = new ApiApplication(
                dataset.datasetId(), dataset.ownerTenantId(), applicantId, tenantId, reason);

        // 재신청 규칙: 키가 만료·폐기된 승인 신청은 진행 중이 아니다 (countInProgress 주석의 표)
        if (applicationRepository.countInProgress(datasetId, applicantId, LocalDateTime.now(clock)) > 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "APPLICATION_IN_PROGRESS",
                    "이 데이터셋에 심사 대기 중이거나 사용 중인 승인 신청이 이미 있습니다.");
        }
        return applicationRepository.save(application);
    }

    /**
     * REQUESTED → APPROVED. 동시에 승인·반려하면 @Version 검사로 늦게 커밋한 쪽이 409(CONFLICT)가 된다.
     * 키는 여기서 발급하지 않는다. 승인되면 신청자가 {@link #issueKey}로 직접 받는다 (원문을 승인자가 아니라 쓰는 사람만 보게).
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

    /**
     * 승인된 신청의 API 키를 신청자 본인이 발급받는다 (FR-07). 원문은 반환값으로 한 번만 나가고 저장하지 않는다.
     *
     * <p>신청자만 받는다: 키를 실제로 쓰는 사람만 원문을 보게 한다. 같은 테넌트의 다른 회원, 소유 테넌트는 403.
     *
     * @throws BusinessException 404 제3 테넌트이거나 없는 신청
     * @throws ForbiddenException 403 신청자 본인이 아님
     * @throws InvalidStateException 409 승인되지 않은 신청, 데이터셋이 PUBLISHED가 아님
     * @throws BusinessException 409 API_KEY_ALREADY_ISSUED 이미 발급됨 (동시 요청은 UNIQUE 위반으로 409 DUPLICATE)
     */
    @Transactional
    public IssuedApiKey issueKey(Long applicationId, Long memberId) {
        TenantContext.require();
        ApiApplication application = applicationRepository.findVisibleById(applicationId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "활용 신청을 찾을 수 없습니다."));
        if (!application.getApplicantId().equals(memberId)) {
            throw new ForbiddenException();
        }
        if (application.getStatus() != ApplicationStatus.APPROVED) {
            throw new InvalidStateException("승인된 신청만 API 키를 발급받을 수 있습니다.");
        }
        // 승인 뒤 폐기된 데이터셋에는 키를 내주지 않는다 (결정 I와 같은 이유). 신청자에게는 Dataset이 필터로 안 보여 PUBLISHED 전용 쿼리로 확인
        if (!publishedDatasetQuery.isPublished(application.getDatasetId())) {
            throw new InvalidStateException("공개 중(PUBLISHED)인 데이터셋이 아니라 API 키를 발급할 수 없습니다.");
        }
        if (apiKeyRepository.existsByApplicationId(applicationId)) {
            throw new BusinessException(HttpStatus.CONFLICT, "API_KEY_ALREADY_ISSUED",
                    "이 신청의 API 키는 이미 발급됐습니다. 원문은 다시 볼 수 없습니다.");
        }
        return apiKeyService.issue(application.getId(), application.getOwnerTenantId(), application.getApplicantTenantId());
    }

    /**
     * 신청의 API 키를 폐기한다 (FR-07). 데이터셋 소유 테넌트만 할 수 있다 (결정 ③: 키 관리는 데이터 제공자 책임, 신청자는 폐기 불가).
     * 폐기 뒤 신청자는 바로 재신청할 수 있다 (재신청 규칙).
     *
     * @throws BusinessException 404 제3 테넌트이거나 없는 신청, 키가 아직 발급되지 않음
     * @throws ForbiddenException 403 신청 테넌트(소유 테넌트가 아님)
     * @throws InvalidStateException 409 이미 REVOKED·EXPIRED
     */
    @Transactional
    public ApplicationView revokeKey(Long applicationId) {
        ApiApplication application = getReviewable(applicationId);
        return new ApplicationView(application, apiKeyService.revoke(applicationId));
    }

    /** 요청자가 낸 신청 목록 (최근 순). 키 정보(원문 제외)를 붙인다. */
    @Transactional(readOnly = true)
    public Page<ApplicationView> listMine(Long applicantId, int page, int size) {
        PageRanges.check(page, size, MAX_PAGE_SIZE);
        TenantContext.require();
        return withKeys(applicationRepository.findByApplicantId(applicantId, latestFirst(page, size)));
    }

    /** 현재 테넌트(소유 테넌트)로 들어온 신청 목록 (최근 순). 키 정보(원문 제외)를 붙인다. */
    @Transactional(readOnly = true)
    public Page<ApplicationView> listReceived(int page, int size) {
        PageRanges.check(page, size, MAX_PAGE_SIZE);
        Long tenantId = TenantContext.require();
        return withKeys(applicationRepository.findByOwnerTenantId(tenantId, latestFirst(page, size)));
    }

    /** 페이지의 신청 ID를 IN으로 묶어 키를 한 번에 읽는다. 쿼리 수는 신청 수와 무관하게 목록 + count + 키 1. */
    private Page<ApplicationView> withKeys(Page<ApiApplication> applications) {
        List<Long> ids = applications.getContent().stream().map(ApiApplication::getId).toList();
        Map<Long, ApiKey> keys = ids.isEmpty() ? Map.of() : apiKeyRepository.findByApplicationIdIn(ids).stream()
                .collect(Collectors.toMap(ApiKey::getApplicationId, Function.identity()));
        return applications.map(a -> new ApplicationView(a, keys.get(a.getId())));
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
