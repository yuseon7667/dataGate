-- V3: 데이터셋과 컬럼 메타데이터
-- 설계 기준: Notion "ERD 자세한 사항" 3-3 Dataset, 3-4 DatasetColumn
-- data_row는 CSV 적재 작업(12/12)에서 V4로 추가한다.

CREATE TABLE dataset (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id        BIGINT       NOT NULL,
    name             VARCHAR(200) NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    dataset_version  INT          NOT NULL DEFAULT 1,
    lock_version     BIGINT       NOT NULL DEFAULT 0,
    row_count        BIGINT       NOT NULL DEFAULT 0,
    created_at       DATETIME     NOT NULL,
    updated_at       DATETIME     NOT NULL,
    PRIMARY KEY (id),
    -- 같은 테넌트 안에서만 이름 중복 금지. collation이 _ci라서 대소문자만 다른 이름도 중복이다.
    -- tenant_id로 시작하므로 FK 인덱스도 겸한다.
    CONSTRAINT uk_dataset_tenant_name UNIQUE (tenant_id, name),
    CONSTRAINT fk_dataset_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE dataset_column (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    dataset_id        BIGINT       NOT NULL,
    source_name       VARCHAR(200) NOT NULL,
    std_name          VARCHAR(200) NOT NULL,
    data_type         VARCHAR(50)  NOT NULL,
    ordinal_position  INT          NOT NULL,
    created_at        DATETIME     NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_dataset_column_source_name UNIQUE (dataset_id, source_name),
    CONSTRAINT uk_dataset_column_std_name UNIQUE (dataset_id, std_name),
    CONSTRAINT fk_dataset_column_dataset FOREIGN KEY (dataset_id) REFERENCES dataset (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
