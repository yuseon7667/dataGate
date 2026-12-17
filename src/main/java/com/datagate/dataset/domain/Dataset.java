package com.datagate.dataset.domain;

import com.datagate.common.common.BaseTimeEntity;
import com.datagate.common.error.InvalidStateException;
import com.datagate.common.tenant.TenantFilters;
import com.datagate.tenant.domain.Tenant;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.Filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 테넌트가 등록한 데이터셋. 이름은 같은 테넌트 안에서만 유일하다 (대소문자 무시, DB collation 기준).
 *
 * <p>테넌트 소유 엔티티라 테넌트 필터(FR-03)를 건다. JPQL·파생 쿼리는 현재 테넌트(TenantContext)의 데이터셋만 본다.
 * findById(em.find)에는 필터가 걸리지 않으므로 단건 조회는 {@code DatasetRepository.findVisibleById}를 쓴다.
 *
 * <p>datasetVersion은 업무상 버전(데이터 교체 시 증가), lockVersion은 JPA 낙관적 락용이다. 둘을 섞지 않는다.
 */
@Entity
@Table(
        name = "dataset",
        uniqueConstraints = @UniqueConstraint(name = "uk_dataset_tenant_name", columnNames = {"tenant_id", "name"})
)
@Filter(name = TenantFilters.NAME, condition = TenantFilters.CONDITION)
public class Dataset extends BaseTimeEntity {

    public static final int NAME_MAX_LENGTH = 200;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 단방향 N:1. Tenant 쪽에 datasets 컬렉션을 두지 않는다.
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tenant_id", nullable = false)
    private Tenant tenant;

    @Column(name = "name", nullable = false, length = NAME_MAX_LENGTH)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private DatasetStatus status;

    @Column(name = "dataset_version", nullable = false)
    private int datasetVersion;

    @Version
    @Column(name = "lock_version", nullable = false)
    private Long lockVersion;

    @Column(name = "row_count", nullable = false)
    private long rowCount;

    // 컬럼은 데이터셋 없이 존재하지 않으므로 저장·삭제를 데이터셋에 묶는다.
    @OneToMany(mappedBy = "dataset", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("ordinalPosition ASC")
    private List<DatasetColumn> columns = new ArrayList<>();

    protected Dataset() {
    }

    public Dataset(Tenant tenant, String name) {
        if (tenant == null) {
            throw new IllegalArgumentException("데이터셋은 반드시 테넌트에 소속되어야 합니다.");
        }
        this.tenant = tenant;
        this.name = normalizeName(name);
        this.status = DatasetStatus.DRAFT;
        this.datasetVersion = 1;
        this.rowCount = 0;
    }

    /**
     * 앞뒤 공백만 없앤다. 화면에 보이는 이름이라 대소문자는 입력 그대로 둔다.
     * 중복 판단은 DB collation(utf8mb4_unicode_ci)이 대소문자를 무시해서 한다.
     */
    public static String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("데이터셋 이름은 필수입니다.");
        }
        String normalized = name.strip();
        if (normalized.length() > NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("데이터셋 이름은 " + NAME_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return normalized;
    }

    /**
     * 컬럼을 추가하고 양방향 연관관계를 함께 맞춘다. 컬럼 순서와 이름 중복은 DatasetColumn과 DB 제약이 검증한다.
     */
    public DatasetColumn addColumn(String sourceName, String stdName, ColumnDataType dataType, int ordinalPosition) {
        DatasetColumn column = new DatasetColumn(this, sourceName, stdName, dataType, ordinalPosition);
        columns.add(column);
        return column;
    }

    /** 모든 컬럼을 지운다. orphanRemoval로 DB에서도 삭제된다. */
    public void clearColumns() {
        columns.clear();
    }

    /**
     * CSV 적재를 마치고 행 수를 기록한다. 이미 적재된 데이터를 바꾼 경우(기존 행 수 > 0)에만 업무 버전을 올린다.
     * 0행 적재는 허용하지 않으므로 "행 수 > 0"이 곧 "적재된 적 있음"이다.
     */
    public void completeLoad(long loadedRowCount) {
        if (loadedRowCount < 1) {
            throw new IllegalArgumentException("적재한 행이 1개 이상이어야 합니다.");
        }
        if (this.rowCount > 0) {
            this.datasetVersion++;
        }
        this.rowCount = loadedRowCount;
    }

    /**
     * DRAFT → PUBLISHED. 적재된 데이터가 없으면 공개할 수 없다.
     *
     * @throws InvalidStateException DRAFT가 아니거나 행 수가 0
     */
    public void publish() {
        checkTransition(DatasetStatus.PUBLISHED);
        if (rowCount < 1) {
            throw new InvalidStateException("적재된 데이터가 없는 데이터셋은 공개할 수 없습니다.");
        }
        this.status = DatasetStatus.PUBLISHED;
    }

    /**
     * PUBLISHED → DEPRECATED.
     *
     * @throws InvalidStateException PUBLISHED가 아님
     */
    public void deprecate() {
        checkTransition(DatasetStatus.DEPRECATED);
        this.status = DatasetStatus.DEPRECATED;
    }

    /**
     * CSV 업로드 전에 부른다. DRAFT와 PUBLISHED는 업로드(데이터 교체)를 허용하고, DEPRECATED는 거부한다.
     * PUBLISHED에서 재업로드해도 상태는 그대로이고 업무 버전만 오른다({@link #completeLoad}).
     *
     * @throws InvalidStateException DEPRECATED
     */
    public void ensureLoadable() {
        if (status == DatasetStatus.DEPRECATED) {
            throw new InvalidStateException("폐기된(DEPRECATED) 데이터셋에는 데이터를 올릴 수 없습니다.");
        }
    }

    private void checkTransition(DatasetStatus next) {
        if (!status.canTransitionTo(next)) {
            throw new InvalidStateException("데이터셋 상태를 " + status + "에서 " + next + "(으)로 바꿀 수 없습니다.");
        }
    }

    public Long getId() {
        return id;
    }

    public Tenant getTenant() {
        return tenant;
    }

    public String getName() {
        return name;
    }

    public DatasetStatus getStatus() {
        return status;
    }

    public int getDatasetVersion() {
        return datasetVersion;
    }

    public Long getLockVersion() {
        return lockVersion;
    }

    public long getRowCount() {
        return rowCount;
    }

    public List<DatasetColumn> getColumns() {
        return Collections.unmodifiableList(columns);
    }
}
