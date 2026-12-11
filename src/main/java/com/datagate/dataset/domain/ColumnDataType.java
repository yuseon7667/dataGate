package com.datagate.dataset.domain;

/**
 * 데이터셋 컬럼의 데이터 타입. CSV 업로드(12/12) 때 값을 보고 이 중 하나로 판단한다.
 */
public enum ColumnDataType {
    STRING,
    INTEGER,
    DECIMAL,
    BOOLEAN,
    DATE,
    DATETIME
}
