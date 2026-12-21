package com.datagate.openapi.application;

import com.datagate.common.error.BusinessException;
import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.openapi.domain.RowCursor;
import com.datagate.openapi.domain.RowFilters;
import com.datagate.openapi.infra.DataRowQuery;
import com.datagate.openapi.infra.DataRowQuery.RawRow;
import com.datagate.openapi.infra.OpenApiDatasetQuery;
import com.datagate.openapi.infra.OpenApiDatasetQuery.PublishedColumn;
import com.datagate.openapi.infra.OpenApiDatasetQuery.PublishedDataset;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Open API 데이터셋·행 조회 (FR-08). 키의 데이터셋이 아니거나, 없거나, PUBLISHED가 아니면 모두 같은 404 (결정 3·4).
 * 다른 데이터셋이 있는지, 폐기됐는지를 응답으로 구분할 수 없게 한다. 모든 조회가 {@link #findAccessible} 한 곳을 거친다.
 *
 * <p>클래스 전체가 readOnly 트랜잭션이다. 행 조회에서 데이터셋 버전과 행을 같은 트랜잭션에서 읽으면, MySQL REPEATABLE READ에서
 * 둘 다 같은 스냅샷을 본다. 재업로드는 행 삭제·적재·버전 증가를 한 트랜잭션에서 하므로 한 페이지에 두 버전이 섞이지 않는다.
 */
@Service
@Transactional(readOnly = true)
public class OpenApiDatasetService {

    static final String NOT_FOUND_MESSAGE = "데이터셋을 찾을 수 없습니다.";
    public static final int DEFAULT_ROW_PAGE_SIZE = 100;
    public static final int MAX_ROW_PAGE_SIZE = 1000;

    private static final TypeReference<Map<String, String>> PAYLOAD_TYPE = new TypeReference<>() {
    };

    private final OpenApiDatasetQuery datasetQuery;
    private final DataRowQuery dataRowQuery;
    private final JsonMapper jsonMapper;

    public OpenApiDatasetService(OpenApiDatasetQuery datasetQuery, DataRowQuery dataRowQuery, JsonMapper jsonMapper) {
        this.datasetQuery = datasetQuery;
        this.dataRowQuery = dataRowQuery;
        this.jsonMapper = jsonMapper;
    }

    public DatasetView get(OpenApiPrincipal principal, long datasetId) {
        PublishedDataset dataset = findAccessible(principal, datasetId);
        return new DatasetView(dataset, datasetQuery.findColumns(dataset.datasetId()));
    }

    /**
     * 행 한 페이지 (row_no 오름차순). 확인 순서: 데이터셋 접근(404) → size·cursor 형식(400) → 커서 버전(409) → 필터 컬럼(400).
     * 쿼리는 데이터셋·컬럼·행 3개로 고정이다.
     *
     * @param size   null이면 기본 100. 1~1000
     * @param cursor null이면 첫 페이지
     */
    public RowPage rows(OpenApiPrincipal principal, long datasetId, RowFilters filters, Integer size, String cursor) {
        PublishedDataset dataset = findAccessible(principal, datasetId);
        int pageSize = validSize(size);
        long afterRowNo = 0;
        if (cursor != null) {
            RowCursor decoded = RowCursor.decode(cursor);
            if (decoded.datasetVersion() != dataset.datasetVersion()) {
                throw new BusinessException(HttpStatus.CONFLICT, "CURSOR_EXPIRED",
                        "데이터셋이 다시 적재되어 이 cursor를 쓸 수 없습니다. cursor 없이 처음부터 다시 조회하세요.");
            }
            afterRowNo = decoded.lastRowNo();
        }
        List<String> stdNames = datasetQuery.findColumns(dataset.datasetId()).stream().map(PublishedColumn::stdName).toList();
        filters.requireKnown(stdNames);

        List<RawRow> raw = dataRowQuery.find(dataset.datasetId(), afterRowNo, filters, pageSize + 1);
        boolean hasNext = raw.size() > pageSize;
        List<RawRow> page = hasNext ? raw.subList(0, pageSize) : raw;
        List<RowView> rows = page.stream().map(row -> new RowView(row.rowNo(), orderedValues(row, stdNames))).toList();
        String nextCursor = hasNext
                ? new RowCursor(dataset.datasetVersion(), page.getLast().rowNo()).encode()
                : null;
        return new RowPage(dataset.datasetId(), dataset.datasetVersion(), rows, pageSize, hasNext, nextCursor);
    }

    /**
     * 경로의 ID가 키의 데이터셋과 같은지 먼저 보고, 같을 때만 키의 데이터셋 ID로 조회한다.
     * PUBLISHED 확인은 호출마다 한다 (키 발급 뒤 폐기될 수 있다).
     */
    private PublishedDataset findAccessible(OpenApiPrincipal principal, long datasetId) {
        if (!principal.canAccess(datasetId)) {
            throw notFound();
        }
        return datasetQuery.findPublished(principal.datasetId()).orElseThrow(OpenApiDatasetService::notFound);
    }

    private static int validSize(Integer size) {
        if (size == null) {
            return DEFAULT_ROW_PAGE_SIZE;
        }
        if (size < 1 || size > MAX_ROW_PAGE_SIZE) {
            throw new IllegalArgumentException("size는 1~" + MAX_ROW_PAGE_SIZE + " 사이여야 합니다.");
        }
        return size;
    }

    /** MySQL JSON은 키 순서를 바꿔 저장한다. 컬럼 순서(ordinal_position)대로 다시 담는다 (결정 B-H). */
    private Map<String, String> orderedValues(RawRow row, List<String> stdNames) {
        Map<String, String> stored = jsonMapper.readValue(row.payloadJson(), PAYLOAD_TYPE);
        Map<String, String> ordered = new LinkedHashMap<>(stdNames.size() * 2);
        for (String name : stdNames) {
            ordered.put(name, stored.get(name));
        }
        return ordered;
    }

    private static BusinessException notFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", NOT_FOUND_MESSAGE);
    }

    public record DatasetView(PublishedDataset dataset, List<PublishedColumn> columns) {
    }

    public record RowView(long rowNo, Map<String, String> values) {
    }

    /** @param nextCursor 다음 페이지가 없으면 null */
    public record RowPage(long datasetId, int datasetVersion, List<RowView> rows, int size, boolean hasNext, String nextCursor) {
    }
}
