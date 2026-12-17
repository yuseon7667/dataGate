package com.datagate.dataset.application;

import com.datagate.common.error.BusinessException;
import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.ColumnTypeInferrer;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetColumn;
import com.datagate.dataset.domain.StdNameConverter;
import com.datagate.dataset.infra.DataRowJdbcRepository;
import com.datagate.dataset.infra.DataRowJdbcRepository.DataRowRecord;
import com.datagate.dataset.infra.DatasetRepository;
import jakarta.persistence.EntityManager;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * CSV 업로드 → 컬럼 메타데이터 교체 → data_row 배치 적재 (FR-04).
 *
 * <p>파일을 두 번 읽는다. std_name의 _dt 접미사는 타입을 알아야 붙일 수 있고, 타입은 끝까지 읽어야 확정되기 때문이다.
 * <ol>
 *   <li>1차: UTF-8·헤더·행마다 값 개수를 검증하고 컬럼별 타입을 판단한다. 이 단계에서는 DB에 쓰지 않는다</li>
 *   <li>컬럼 교체(clearColumns → flush → addColumn), 기존 행 삭제</li>
 *   <li>2차: std_name을 키로 한 JSON payload를 batch-size 행씩 batchUpdate</li>
 *   <li>{@link Dataset#completeLoad}로 행 수 기록, 재적재면 업무 버전 증가</li>
 * </ol>
 * 두 번 모두 한 줄씩 읽으므로 메모리는 행 수가 아니라 배치 크기에 비례한다. 전체가 한 트랜잭션이라 중간에 실패하면 기존 데이터가 그대로 남는다.
 */
@Service
public class DatasetUploadService {

    private static final Logger log = LoggerFactory.getLogger(DatasetUploadService.class);

    private static final CSVFormat FORMAT = CSVFormat.DEFAULT.builder()
            .setIgnoreEmptyLines(true)
            .get();
    private static final char BOM = '﻿';

    private final DatasetRepository datasetRepository;
    private final DataRowJdbcRepository dataRowRepository;
    private final EntityManager em;
    private final JsonMapper jsonMapper;
    private final int batchSize;

    public DatasetUploadService(DatasetRepository datasetRepository, DataRowJdbcRepository dataRowRepository,
                                EntityManager em, JsonMapper jsonMapper,
                                @Value("${datagate.upload.batch-size}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("datagate.upload.batch-size는 1 이상이어야 합니다.");
        }
        this.datasetRepository = datasetRepository;
        this.dataRowRepository = dataRowRepository;
        this.em = em;
        this.jsonMapper = jsonMapper;
        this.batchSize = batchSize;
    }

    /**
     * @param tenantId 요청자의 테넌트 (토큰에서 꺼낸 값)
     * @throws BusinessException 404 다른 테넌트이거나 없는 데이터셋, 409 DEPRECATED 데이터셋, 400 CSV 형식 오류
     */
    @Transactional
    public DatasetUploadResult upload(Long tenantId, Long datasetId, CsvInput input) {
        long start = System.nanoTime();
        Dataset dataset = datasetRepository.findByIdAndTenantId(datasetId, tenantId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "데이터셋을 찾을 수 없습니다."));
        // 파일을 읽기 전에 확인한다. DEPRECATED면 409
        dataset.ensureLoadable();

        Scan scan = scan(input);
        List<String> stdNames = toStdNames(scan);
        long scanned = System.nanoTime();

        replaceColumns(dataset, scan, stdNames);
        dataRowRepository.deleteByDatasetId(dataset.getId());
        long loadedRows = load(dataset.getId(), input, stdNames, scan.rowCount());
        dataset.completeLoad(loadedRows);
        long end = System.nanoTime();

        DatasetUploadResult result = DatasetUploadResult.of(dataset, millis(start, scanned), millis(scanned, end), millis(start, end));
        log.info("dataset upload: datasetId={}, rows={}, columns={}, batchSize={}, scanMs={}, loadMs={}, totalMs={}",
                dataset.getId(), loadedRows, stdNames.size(), batchSize, result.scanMs(), result.loadMs(), result.totalMs());
        return result;
    }

    /** 1차 읽기: 검증과 타입 판단. 값은 저장하지 않는다. */
    private Scan scan(CsvInput input) {
        try (Reader reader = utf8Reader(input); CSVParser parser = FORMAT.parse(reader)) {
            Iterator<CSVRecord> records = parser.iterator();
            if (!records.hasNext()) {
                throw invalid("빈 파일입니다.");
            }
            List<String> headers = readHeaders(records.next());
            List<ColumnTypeInferrer> inferrers = headers.stream().map(h -> new ColumnTypeInferrer()).toList();

            long rowNo = 0;
            while (records.hasNext()) {
                CSVRecord record = records.next();
                rowNo++;
                if (record.size() != headers.size()) {
                    throw invalid(rowNo + "번째 데이터 행의 값 개수(" + record.size() + ")가 헤더 개수(" + headers.size() + ")와 다릅니다.");
                }
                for (int i = 0; i < headers.size(); i++) {
                    inferrers.get(i).accept(record.get(i));
                }
            }
            if (rowNo == 0) {
                throw invalid("데이터 행이 없습니다. 헤더 아래에 1행 이상 필요합니다.");
            }
            return new Scan(headers, inferrers.stream().map(ColumnTypeInferrer::result).toList(), rowNo);
        } catch (IOException | UncheckedIOException e) {
            throw readFailure(e);
        }
    }

    private static List<String> readHeaders(CSVRecord headerRecord) {
        List<String> headers = new ArrayList<>(headerRecord.size());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < headerRecord.size(); i++) {
            String header = headerRecord.get(i);
            if (i == 0 && !header.isEmpty() && header.charAt(0) == BOM) {
                header = header.substring(1); // 엑셀이 UTF-8로 저장할 때 붙이는 BOM
            }
            header = header.strip();
            if (header.isEmpty()) {
                throw invalid((i + 1) + "번째 헤더가 비어 있습니다.");
            }
            if (header.length() > DatasetColumn.NAME_MAX_LENGTH) {
                throw invalid((i + 1) + "번째 헤더가 " + DatasetColumn.NAME_MAX_LENGTH + "자를 넘습니다.");
            }
            // source_name UNIQUE가 대소문자를 무시하는 collation이라 여기서도 대소문자 무시로 본다
            if (!seen.add(header.toLowerCase(Locale.ROOT))) {
                throw invalid("헤더 '" + header + "'가 중복됩니다.");
            }
            headers.add(header);
        }
        return headers;
    }

    private static List<String> toStdNames(Scan scan) {
        try {
            return StdNameConverter.convert(scan.headers(), scan.types());
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    private void replaceColumns(Dataset dataset, Scan scan, List<String> stdNames) {
        dataset.clearColumns();
        // flush하지 않으면 Hibernate가 새 컬럼 INSERT를 기존 컬럼 DELETE보다 먼저 실행해 UNIQUE(dataset_id, source_name)에 걸린다
        em.flush();
        for (int i = 0; i < stdNames.size(); i++) {
            dataset.addColumn(scan.headers().get(i), stdNames.get(i), scan.types().get(i), i + 1);
        }
        em.flush();
    }

    /** 2차 읽기: std_name을 키로 한 JSON으로 바꿔 배치 적재한다. */
    private long load(long datasetId, CsvInput input, List<String> stdNames, long expectedRows) {
        List<DataRowRecord> batch = new ArrayList<>(Math.min(batchSize, (int) Math.min(expectedRows, Integer.MAX_VALUE)));
        long rowNo = 0;
        try (Reader reader = utf8Reader(input); CSVParser parser = FORMAT.parse(reader)) {
            Iterator<CSVRecord> records = parser.iterator();
            records.next(); // 헤더 (1차에서 검증함)
            while (records.hasNext()) {
                CSVRecord record = records.next();
                rowNo++;
                if (record.size() != stdNames.size() || rowNo > expectedRows) {
                    // 1차에서 검증했으므로 같은 파일이면 생기지 않는다. 롤백시키려고 예외를 던진다
                    throw new IllegalStateException("업로드 파일을 두 번째로 읽을 때 내용이 달라졌습니다.");
                }
                batch.add(new DataRowRecord(rowNo, toPayload(stdNames, record)));
                if (batch.size() == batchSize) {
                    dataRowRepository.insertBatch(datasetId, batch);
                    batch.clear();
                }
            }
            dataRowRepository.insertBatch(datasetId, batch);
        } catch (IOException | UncheckedIOException e) {
            throw readFailure(e);
        }
        if (rowNo != expectedRows) {
            throw new IllegalStateException("업로드 파일을 두 번째로 읽을 때 행 수가 달라졌습니다.");
        }
        return rowNo;
    }

    private String toPayload(List<String> stdNames, CSVRecord record) {
        Map<String, String> payload = new LinkedHashMap<>(stdNames.size() * 2);
        for (int i = 0; i < stdNames.size(); i++) {
            payload.put(stdNames.get(i), record.get(i));
        }
        return jsonMapper.writeValueAsString(payload);
    }

    /** UTF-8이 아닌 바이트를 만나면 '?'로 바꾸지 않고 오류를 낸다. */
    private static Reader utf8Reader(CsvInput input) throws IOException {
        return new InputStreamReader(input.open(), StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT));
    }

    private static BusinessException readFailure(Exception e) {
        // Commons CSV가 읽기 오류를 UncheckedIOException 등으로 감싸므로 원인을 따라 내려간다
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof CharacterCodingException) {
                return invalid("UTF-8 인코딩 파일만 올릴 수 있습니다.");
            }
        }
        return invalid("CSV를 읽을 수 없습니다. 따옴표 짝 등 형식을 확인해 주세요.");
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_CSV", message);
    }

    private static long millis(long fromNanos, long toNanos) {
        return (toNanos - fromNanos) / 1_000_000;
    }

    private record Scan(List<String> headers, List<ColumnDataType> types, long rowCount) {
    }
}
