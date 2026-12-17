package com.datagate.dataset.domain;

import com.datagate.common.error.InvalidStateException;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DatasetTest {

    private final Tenant tenant = new Tenant("테넌트", "tenant-a", TenantPlan.FREE);

    @Test
    @DisplayName("생성하면 DRAFT, 업무 버전 1, 행 수 0으로 시작한다")
    void defaults() {
        Dataset dataset = new Dataset(tenant, "서울시 따릉이 대여소");

        assertThat(dataset.getTenant()).isSameAs(tenant);
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.DRAFT);
        assertThat(dataset.getDatasetVersion()).isEqualTo(1);
        assertThat(dataset.getRowCount()).isZero();
        assertThat(dataset.getColumns()).isEmpty();
    }

    @Test
    @DisplayName("이름의 앞뒤 공백은 없애고 대소문자는 그대로 둔다")
    void nameIsStrippedButKeepsCase() {
        assertThat(new Dataset(tenant, "  Sales Report 2026 ").getName()).isEqualTo("Sales Report 2026");
    }

    @Test
    @DisplayName("이름 200자는 허용하고 201자는 거부한다 (공백 제거 후 길이 기준)")
    void nameLengthBoundary() {
        assertThat(new Dataset(tenant, "a".repeat(200)).getName()).hasSize(200);
        assertThat(new Dataset(tenant, " " + "a".repeat(200) + " ").getName()).hasSize(200);
        assertThatThrownBy(() -> new Dataset(tenant, "a".repeat(201)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t"})
    @DisplayName("이름이 비어 있으면 거부한다")
    void blankName(String name) {
        assertThatThrownBy(() -> new Dataset(tenant, name)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("테넌트 없이는 만들 수 없다")
    void tenantRequired() {
        assertThatThrownBy(() -> new Dataset(null, "이름")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("addColumn은 양방향 연관관계를 함께 맞추고, 컬럼 목록은 밖에서 바꿀 수 없다")
    void addColumn() {
        Dataset dataset = new Dataset(tenant, "이름");

        DatasetColumn column = dataset.addColumn("대여소명", "rntl_nm", ColumnDataType.STRING, 1);

        assertThat(column.getDataset()).isSameAs(dataset);
        assertThat(dataset.getColumns()).containsExactly(column);
        assertThatThrownBy(() -> dataset.getColumns().clear()).isInstanceOf(UnsupportedOperationException.class);

        dataset.clearColumns();
        assertThat(dataset.getColumns()).isEmpty();
    }

    @Test
    @DisplayName("첫 적재는 행 수만 기록하고 업무 버전은 1 그대로다")
    void firstLoadKeepsVersion() {
        Dataset dataset = new Dataset(tenant, "이름");

        dataset.completeLoad(1);

        assertThat(dataset.getRowCount()).isEqualTo(1);
        assertThat(dataset.getDatasetVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("이미 적재된 데이터를 바꾸면 행 수를 새 값으로 바꾸고 업무 버전을 1 올린다")
    void reloadIncrementsVersion() {
        Dataset dataset = new Dataset(tenant, "이름");
        dataset.completeLoad(100_000);

        dataset.completeLoad(3);
        assertThat(dataset.getRowCount()).isEqualTo(3);
        assertThat(dataset.getDatasetVersion()).isEqualTo(2);

        dataset.completeLoad(3);
        assertThat(dataset.getDatasetVersion()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    @DisplayName("0행 이하 적재는 거부하고 상태를 바꾸지 않는다")
    void zeroRowsRejected(long rows) {
        Dataset dataset = new Dataset(tenant, "이름");
        dataset.completeLoad(5);

        assertThatThrownBy(() -> dataset.completeLoad(rows)).isInstanceOf(IllegalArgumentException.class);
        assertThat(dataset.getRowCount()).isEqualTo(5);
        assertThat(dataset.getDatasetVersion()).isEqualTo(1);
    }

    // ---------- 상태 전이 (FR-05) ----------

    @Test
    @DisplayName("적재된 DRAFT는 공개하고, 공개된 데이터셋은 폐기할 수 있다")
    void publishThenDeprecate() {
        Dataset dataset = loaded();

        dataset.publish();
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.PUBLISHED);

        dataset.deprecate();
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.DEPRECATED);
    }

    @Test
    @DisplayName("적재된 데이터가 없는 DRAFT는 공개할 수 없고 DRAFT로 남는다")
    void publishWithoutRowsRejected() {
        Dataset dataset = new Dataset(tenant, "이름");

        assertThatThrownBy(dataset::publish)
                .isInstanceOfSatisfying(InvalidStateException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getCode()).isEqualTo("INVALID_STATE");
                });
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.DRAFT);
    }

    @Test
    @DisplayName("행이 1개면 공개할 수 있다 (경계값)")
    void publishWithOneRow() {
        Dataset dataset = new Dataset(tenant, "이름");
        dataset.completeLoad(1);

        dataset.publish();

        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.PUBLISHED);
    }

    @Test
    @DisplayName("DRAFT는 바로 폐기할 수 없다 (단계 건너뛰기 금지)")
    void deprecateDraftRejected() {
        Dataset dataset = loaded();

        assertThatThrownBy(dataset::deprecate).isInstanceOf(InvalidStateException.class);
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.DRAFT);
    }

    @Test
    @DisplayName("이미 공개된 데이터셋을 다시 공개할 수 없다")
    void publishTwiceRejected() {
        Dataset dataset = loaded();
        dataset.publish();

        assertThatThrownBy(dataset::publish).isInstanceOf(InvalidStateException.class);
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.PUBLISHED);
    }

    @Test
    @DisplayName("폐기된 데이터셋은 다시 공개하거나 폐기할 수 없다")
    void deprecatedIsFinal() {
        Dataset dataset = loaded();
        dataset.publish();
        dataset.deprecate();

        assertThatThrownBy(dataset::publish).isInstanceOf(InvalidStateException.class);
        assertThatThrownBy(dataset::deprecate).isInstanceOf(InvalidStateException.class);
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.DEPRECATED);
    }

    @Test
    @DisplayName("DRAFT와 PUBLISHED는 업로드할 수 있고, DEPRECATED는 거부한다")
    void ensureLoadable() {
        Dataset dataset = new Dataset(tenant, "이름");
        assertThatCode(dataset::ensureLoadable).doesNotThrowAnyException();

        dataset.completeLoad(1);
        dataset.publish();
        assertThatCode(dataset::ensureLoadable).doesNotThrowAnyException();

        dataset.deprecate();
        assertThatThrownBy(dataset::ensureLoadable).isInstanceOf(InvalidStateException.class);
    }

    @Test
    @DisplayName("공개 후 재적재하면 상태는 PUBLISHED 그대로이고 업무 버전이 오른다")
    void reloadAfterPublishKeepsStatus() {
        Dataset dataset = loaded();
        dataset.publish();

        dataset.completeLoad(10);

        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.PUBLISHED);
        assertThat(dataset.getDatasetVersion()).isEqualTo(2);
    }

    private Dataset loaded() {
        Dataset dataset = new Dataset(tenant, "이름");
        dataset.completeLoad(5);
        return dataset;
    }
}
