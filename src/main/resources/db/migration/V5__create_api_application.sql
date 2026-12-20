-- V5: 데이터셋 활용 신청 (FR-06)
-- 설계 기준: Notion "ERD 자세한 사항" 3-6 ApiApplication
-- ERD에 없는 컬럼 4개를 추가한다 (docs/handoff/api-application.md 결정사항 ②③④)
--   owner_tenant_id, applicant_tenant_id: 테넌트 필터 조건(:tenantId in (owner_tenant_id, applicant_tenant_id))용 비정규화
--   reject_reason: 반려 사유 (반려 시 필수)
--   lock_version: 동시 승인 차단(@Version 낙관적 락)
-- 신청 이력을 보존하므로 UNIQUE(dataset_id, applicant_id)를 두지 않는다. 재신청 가능 여부는 서비스가 판단한다.

CREATE TABLE api_application (
    id                   BIGINT      NOT NULL AUTO_INCREMENT,
    dataset_id           BIGINT      NOT NULL,
    owner_tenant_id      BIGINT      NOT NULL,
    applicant_id         BIGINT      NOT NULL,
    applicant_tenant_id  BIGINT      NOT NULL,
    status               VARCHAR(20) NOT NULL DEFAULT 'REQUESTED',
    reason               TEXT        NULL,
    reject_reason        TEXT        NULL,
    reviewed_by          BIGINT      NULL,
    reviewed_at          DATETIME    NULL,
    lock_version         BIGINT      NOT NULL DEFAULT 0,
    created_at           DATETIME    NOT NULL,
    updated_at           DATETIME    NOT NULL,
    PRIMARY KEY (id),
    -- 재신청 확인(같은 데이터셋·같은 신청자). dataset_id로 시작하므로 FK 인덱스도 겸한다
    INDEX idx_api_application_dataset_applicant (dataset_id, applicant_id),
    -- 받은 신청 목록(소유 테넌트)
    INDEX idx_api_application_owner_tenant (owner_tenant_id, status),
    -- 내 신청 목록·필터 조건의 신청 테넌트 쪽
    INDEX idx_api_application_applicant_tenant (applicant_tenant_id),
    CONSTRAINT fk_api_application_dataset FOREIGN KEY (dataset_id) REFERENCES dataset (id),
    CONSTRAINT fk_api_application_owner_tenant FOREIGN KEY (owner_tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_api_application_applicant FOREIGN KEY (applicant_id) REFERENCES member (id),
    CONSTRAINT fk_api_application_applicant_tenant FOREIGN KEY (applicant_tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_api_application_reviewed_by FOREIGN KEY (reviewed_by) REFERENCES member (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
