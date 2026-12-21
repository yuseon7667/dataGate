-- V6: API 키 (FR-07)
-- 설계 기준: Notion "ERD 자세한 사항" 3-7 ApiKey
-- ERD에 없는 컬럼 2개를 추가한다: owner_tenant_id, applicant_tenant_id
--   api_application과 같은 테넌트 필터(:tenantId in (owner_tenant_id, applicant_tenant_id))를 걸기 위한 비정규화
--   (docs/handoff/api-application.md 결정 ②와 같은 방식)
-- 원문 키는 저장하지 않는다. key_hash는 원문 전체의 SHA-256 hex(64자), prefix는 화면에서 키를 구분하는 앞부분이다.

CREATE TABLE api_key (
    id                   BIGINT       NOT NULL AUTO_INCREMENT,
    application_id       BIGINT       NOT NULL,
    owner_tenant_id      BIGINT       NOT NULL,
    applicant_tenant_id  BIGINT       NOT NULL,
    key_hash             VARCHAR(255) NOT NULL,
    prefix               VARCHAR(20)  NOT NULL,
    expires_at           DATETIME     NOT NULL,
    status               VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    revoked_at           DATETIME     NULL,
    created_at           DATETIME     NOT NULL,
    PRIMARY KEY (id),
    -- 신청 1건당 키 최대 1개. 동시 발급 요청(버튼 두 번)도 이 제약이 막는다. FK 인덱스도 겸한다
    CONSTRAINT uk_api_key_application UNIQUE (application_id),
    -- Open API 인증(FR-08)에서 요청 키의 해시로 바로 찾는다
    CONSTRAINT uk_api_key_hash UNIQUE (key_hash),
    INDEX idx_api_key_owner_tenant (owner_tenant_id),
    INDEX idx_api_key_applicant_tenant (applicant_tenant_id),
    CONSTRAINT fk_api_key_application FOREIGN KEY (application_id) REFERENCES api_application (id),
    CONSTRAINT fk_api_key_owner_tenant FOREIGN KEY (owner_tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_api_key_applicant_tenant FOREIGN KEY (applicant_tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
