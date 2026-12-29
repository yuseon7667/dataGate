package com.datagate.export.application;

import com.datagate.export.domain.ExportFormat;
import com.datagate.openapi.domain.RowFilters;
import com.datagate.openapi.infra.DataRowQuery;
import com.datagate.openapi.infra.DataRowQuery.RawRow;
import com.datagate.openapi.infra.OpenApiDatasetQuery;
import com.datagate.openapi.infra.OpenApiDatasetQuery.PublishedColumn;
import com.datagate.openapi.infra.OpenApiDatasetQuery.PublishedDataset;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 데이터셋 전체를 CSV 또는 ZIP(CSV 1개) 파일로 쓴다 (FR-11 결정 4). batch-size 행씩 읽어 바로 쓰므로 메모리가 행 수에 비례하지 않는다.
 *
 * <p><b>읽기 전체가 REPEATABLE READ 트랜잭션 하나다.</b> 도중에 재업로드가 커밋돼도 처음 버전만 보인다 (ExportSnapshotLearningTest).
 * MySQL 기본값이지만, 바뀌면 파일에 두 버전이 섞이므로 여기에 직접 적는다.
 *
 * <p>테넌트 필터: Open API와 같은 조회(JdbcTemplate, PUBLISHED 조건)를 쓰므로 필터가 걸리지 않는다.
 * 데이터셋 ID는 이용자 입력이 아니라 요청 때 API 키로 확인해 저장한 값이다.
 *
 * <p>CSV: UTF-8(BOM 없음), 첫 줄은 std_name, 값은 원본 그대로. {@code =}·{@code +} 등으로 시작하는 값도 바꾸지 않는다.
 */
@Component
public class ExportFileWriter {

    private static final TypeReference<Map<String, String>> PAYLOAD_TYPE = new TypeReference<>() {
    };

    private final OpenApiDatasetQuery datasetQuery;
    private final DataRowQuery dataRowQuery;
    private final JsonMapper jsonMapper;
    private final int batchSize;

    public ExportFileWriter(OpenApiDatasetQuery datasetQuery, DataRowQuery dataRowQuery, JsonMapper jsonMapper,
                            ExportProperties properties) {
        this.datasetQuery = datasetQuery;
        this.dataRowQuery = dataRowQuery;
        this.jsonMapper = jsonMapper;
        this.batchSize = properties.batchSize();
    }

    /**
     * @return 파일에 담긴 데이터셋 버전
     * @throws ExportSourceUnavailableException 데이터셋이 PUBLISHED가 아님. 이때 파일은 만들지 않는다
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public int write(long datasetId, ExportFormat format, Path target) throws IOException {
        PublishedDataset dataset = datasetQuery.findPublished(datasetId)
                .orElseThrow(() -> new ExportSourceUnavailableException(datasetId));
        List<String> stdNames = datasetQuery.findColumns(datasetId).stream().map(PublishedColumn::stdName).toList();

        try (OutputStream file = Files.newOutputStream(target)) {
            if (format == ExportFormat.ZIP) {
                try (ZipOutputStream zip = new ZipOutputStream(file, StandardCharsets.UTF_8)) {
                    zip.putNextEntry(new ZipEntry("dataset-" + datasetId + ".csv"));
                    writeCsv(dataset, stdNames, zip);
                }
            } else {
                writeCsv(dataset, stdNames, file);
            }
        }
        return dataset.datasetVersion();
    }

    private void writeCsv(PublishedDataset dataset, List<String> stdNames, OutputStream out) throws IOException {
        // 여기서 닫으면 ZIP을 마무리하기 전에 스트림이 닫힌다. flush만 하고 닫기는 write()가 한다
        CSVPrinter csv = CSVFormat.DEFAULT.print(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        csv.printRecord(stdNames);
        long written = 0;
        long lastRowNo = 0;
        List<RawRow> rows;
        do {
            rows = dataRowQuery.find(dataset.datasetId(), lastRowNo, RowFilters.none(), batchSize);
            for (RawRow row : rows) {
                Map<String, String> payload = jsonMapper.readValue(row.payloadJson(), PAYLOAD_TYPE);
                for (String name : stdNames) { // MySQL JSON은 키 순서를 바꿔 저장하므로 컬럼 순서대로 꺼낸다
                    csv.print(payload.get(name));
                }
                csv.println();
                lastRowNo = row.rowNo();
            }
            written += rows.size();
        } while (rows.size() == batchSize);
        csv.flush();
        if (written != dataset.rowCount()) {
            // 일부만 담긴 파일을 완료로 내보내지 않는다
            throw new IllegalStateException("행 수가 다릅니다: 데이터셋 " + dataset.rowCount() + ", 파일 " + written);
        }
    }
}
