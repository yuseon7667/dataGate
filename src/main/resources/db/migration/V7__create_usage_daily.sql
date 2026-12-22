-- V7: API 키별 일일 사용량 (FR-10)
-- 설계 기준: Notion "ERD 자세한 사항" 3-8 UsageDaily (api_key_id, usage_date, call_count, PK (api_key_id, usage_date))
-- ERD에 없는 컬럼 2개를 추가한다: owner_tenant_id, applicant_tenant_id
--   api_key와 같은 테넌트 필터(:tenantId in (owner_tenant_id, applicant_tenant_id))를 걸기 위한 비정규화 (docs/handoff/usage.md 결정 1)
-- 값은 집계 배치가 Redis(rate:{apiKeyId}:{yyyyMMdd})에서 옮겨 upsert한다. 호출이 없던 날은 행이 없다 (0행을 만들지 않음)
-- PK가 (api_key_id, usage_date) UNIQUE를 겸하고, 키별 기간 조회도 이 PK를 탄다

CREATE TABLE usage_daily (
    api_key_id           BIGINT NOT NULL,
    usage_date           DATE   NOT NULL,
    owner_tenant_id      BIGINT NOT NULL,
    applicant_tenant_id  BIGINT NOT NULL,
    call_count           BIGINT NOT NULL,
    PRIMARY KEY (api_key_id, usage_date),
    INDEX idx_usage_daily_owner_tenant (owner_tenant_id),
    INDEX idx_usage_daily_applicant_tenant (applicant_tenant_id),
    CONSTRAINT fk_usage_daily_api_key FOREIGN KEY (api_key_id) REFERENCES api_key (id),
    CONSTRAINT fk_usage_daily_owner_tenant FOREIGN KEY (owner_tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_usage_daily_applicant_tenant FOREIGN KEY (applicant_tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
