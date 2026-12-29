-- V8: 비동기 다운로드 작업 (FR-11)
-- 설계 기준: Notion "ERD 자세한 사항" 3-9 ExportJob
-- ERD에 없는 컬럼 1개를 추가한다: dataset_version (파일을 만든 시점의 데이터셋 버전. 요청 뒤 재업로드될 수 있다)
-- 테넌트 컬럼은 두지 않는다. Open API에는 TenantContext가 없어 이용자 조회는 항상 api_key_id로 범위를 건다 (docs/handoff/export.md 결정 6)

CREATE TABLE export_job (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    dataset_id       BIGINT       NOT NULL,
    api_key_id       BIGINT       NOT NULL,
    file_format      VARCHAR(10)  NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    dataset_version  INT          NULL,
    file_path        VARCHAR(500) NULL,
    -- 테이블 기본 collation(_ci)은 'abc'와 'ABC'를 같게 본다. 서로 다른 요청을 하나로 합치지 않게 바이트 비교(_bin)로 둔다
    idempotency_key  VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    attempt_count    INT          NOT NULL DEFAULT 0,
    started_at       DATETIME     NULL,
    completed_at     DATETIME     NULL,
    expires_at       DATETIME     NULL,
    error_message    TEXT         NULL,
    created_at       DATETIME     NOT NULL,
    updated_at       DATETIME     NOT NULL,
    PRIMARY KEY (id),
    -- 같은 요청이 동시에 와도 작업은 하나만 남는다. api_key_id로 시작하므로 FK 인덱스도 겸한다
    CONSTRAINT uk_export_job_idempotency UNIQUE (api_key_id, idempotency_key),
    -- worker가 PENDING을 오래된 순서로 찾는다
    INDEX idx_export_job_status (status, id),
    INDEX idx_export_job_dataset (dataset_id),
    CONSTRAINT fk_export_job_dataset FOREIGN KEY (dataset_id) REFERENCES dataset (id),
    CONSTRAINT fk_export_job_api_key FOREIGN KEY (api_key_id) REFERENCES api_key (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
