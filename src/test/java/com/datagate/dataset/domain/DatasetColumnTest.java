package com.datagate.dataset.domain;

import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatasetColumnTest {

    private final Dataset dataset = new Dataset(new Tenant("테넌트", "tenant-a", TenantPlan.FREE), "데이터셋");

    @Test
    @DisplayName("원본 컬럼명은 앞뒤 공백만 없애고, 나머지 값은 그대로 저장한다")
    void create() {
        DatasetColumn column = dataset.addColumn("  대여 일시 ", "rntl_dt", ColumnDataType.DATETIME, 3);

        assertThat(column.getSourceName()).isEqualTo("대여 일시");
        assertThat(column.getStdName()).isEqualTo("rntl_dt");
        assertThat(column.getDataType()).isEqualTo(ColumnDataType.DATETIME);
        assertThat(column.getOrdinalPosition()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "rntl_nm", "stn_cd", "col_2", "x1_y2_z3"})
    @DisplayName("snake_case 표준 컬럼명은 허용한다")
    void validStdName(String stdName) {
        assertThat(dataset.addColumn("원본", stdName, ColumnDataType.STRING, 1).getStdName()).isEqualTo(stdName);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"Rntl_nm", "rntl-nm", "1col", "_col", "rntl nm", "대여소_nm", " rntl_nm"})
    @DisplayName("대문자·하이픈·숫자나 밑줄로 시작·공백·한글이 있으면 거부한다")
    void invalidStdName(String stdName) {
        assertThatThrownBy(() -> dataset.addColumn("원본", stdName, ColumnDataType.STRING, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("표준 컬럼명 200자는 허용하고 201자는 거부한다")
    void stdNameLengthBoundary() {
        assertThat(dataset.addColumn("원본", "a".repeat(200), ColumnDataType.STRING, 1).getStdName()).hasSize(200);
        assertThatThrownBy(() -> dataset.addColumn("원본", "a".repeat(201), ColumnDataType.STRING, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("원본 컬럼명 200자는 허용하고 201자나 빈 값은 거부한다")
    void sourceNameBoundary() {
        assertThat(dataset.addColumn("가".repeat(200), "a", ColumnDataType.STRING, 1).getSourceName()).hasSize(200);
        assertThatThrownBy(() -> dataset.addColumn("가".repeat(201), "a", ColumnDataType.STRING, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> dataset.addColumn("  ", "a", ColumnDataType.STRING, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("컬럼 순서는 1부터 허용하고 0은 거부한다")
    void ordinalPositionBoundary() {
        assertThat(dataset.addColumn("원본", "a", ColumnDataType.STRING, 1).getOrdinalPosition()).isEqualTo(1);
        assertThatThrownBy(() -> dataset.addColumn("원본", "a", ColumnDataType.STRING, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("데이터 타입은 필수다")
    void dataTypeRequired() {
        assertThatThrownBy(() -> dataset.addColumn("원본", "a", null, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
