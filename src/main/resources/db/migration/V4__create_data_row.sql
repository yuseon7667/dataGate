-- V4: 데이터셋의 실제 데이터 행
-- 설계 기준: Notion "ERD 자세한 사항" 3-5 DataRow
-- 적재는 JPA 엔티티가 아니라 JdbcTemplate batchUpdate로 한다 (FR-04 대량 적재).

CREATE TABLE data_row (
    dataset_id  BIGINT NOT NULL,
    row_no      BIGINT NOT NULL,
    -- 키는 dataset_column.std_name, 값은 CSV 원본 문자열 그대로. 타입 변환은 조회 시점에 한다.
    payload     JSON   NOT NULL,
    -- dataset_id로 시작하는 PK가 FK 인덱스를 겸한다.
    PRIMARY KEY (dataset_id, row_no),
    CONSTRAINT fk_data_row_dataset FOREIGN KEY (dataset_id) REFERENCES dataset (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
