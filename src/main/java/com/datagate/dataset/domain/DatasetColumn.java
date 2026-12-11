package com.datagate.dataset.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

/**
 * 데이터셋 컬럼 메타데이터. 생성은 {@link Dataset#addColumn}으로만 한다.
 *
 * <p>ERD상 updated_at이 없어서 BaseTimeEntity 대신 created_at만 Auditing으로 채운다.
 * std_name 접미사 규칙(_cd, _nm, _dt)은 CSV 헤더 변환(12/12)에서 적용하고, 여기서는 snake_case 형식만 확인한다.
 */
@Entity
@EntityListeners(AuditingEntityListener.class)
@Table(
        name = "dataset_column",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_dataset_column_source_name", columnNames = {"dataset_id", "source_name"}),
                @UniqueConstraint(name = "uk_dataset_column_std_name", columnNames = {"dataset_id", "std_name"})
        }
)
public class DatasetColumn {

    public static final int NAME_MAX_LENGTH = 200;

    /** 영문 소문자로 시작하고 소문자·숫자·밑줄만 쓴다. */
    private static final Pattern STD_NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_]*$");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "dataset_id", nullable = false)
    private Dataset dataset;

    @Column(name = "source_name", nullable = false, length = NAME_MAX_LENGTH)
    private String sourceName;

    @Column(name = "std_name", nullable = false, length = NAME_MAX_LENGTH)
    private String stdName;

    @Enumerated(EnumType.STRING)
    @Column(name = "data_type", nullable = false, length = 50)
    private ColumnDataType dataType;

    @Column(name = "ordinal_position", nullable = false)
    private int ordinalPosition;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected DatasetColumn() {
    }

    DatasetColumn(Dataset dataset, String sourceName, String stdName, ColumnDataType dataType, int ordinalPosition) {
        if (dataset == null) {
            throw new IllegalArgumentException("컬럼은 반드시 데이터셋에 소속되어야 합니다.");
        }
        if (dataType == null) {
            throw new IllegalArgumentException("컬럼 데이터 타입은 필수입니다.");
        }
        if (ordinalPosition < 1) {
            throw new IllegalArgumentException("컬럼 순서는 1 이상이어야 합니다.");
        }
        this.dataset = dataset;
        this.sourceName = validateSourceName(sourceName);
        this.stdName = validateStdName(stdName);
        this.dataType = dataType;
        this.ordinalPosition = ordinalPosition;
    }

    private static String validateSourceName(String sourceName) {
        if (sourceName == null || sourceName.isBlank()) {
            throw new IllegalArgumentException("원본 컬럼명은 필수입니다.");
        }
        String stripped = sourceName.strip();
        if (stripped.length() > NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("원본 컬럼명은 " + NAME_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return stripped;
    }

    private static String validateStdName(String stdName) {
        if (stdName == null || stdName.length() > NAME_MAX_LENGTH || !STD_NAME_PATTERN.matcher(stdName).matches()) {
            throw new IllegalArgumentException(
                    "표준 컬럼명은 영문 소문자로 시작하고 소문자·숫자·밑줄만 쓴 " + NAME_MAX_LENGTH + "자 이하여야 합니다.");
        }
        return stdName;
    }

    public Long getId() {
        return id;
    }

    public Dataset getDataset() {
        return dataset;
    }

    public String getSourceName() {
        return sourceName;
    }

    public String getStdName() {
        return stdName;
    }

    public ColumnDataType getDataType() {
        return dataType;
    }

    public int getOrdinalPosition() {
        return ordinalPosition;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
