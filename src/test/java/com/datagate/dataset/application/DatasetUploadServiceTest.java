package com.datagate.dataset.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.error.BusinessException;
import com.datagate.common.tenant.TenantContext;
import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * CSV 업로드 서비스를 실제 MySQL에서 확인한다.
 *
 * <p>테스트 메서드에 @Transactional을 걸지 않는다. 서비스 트랜잭션이 실제로 커밋·롤백되는지,
 * 재업로드 때 컬럼 DELETE·INSERT 순서(flush) 문제가 실제 커밋에서 생기지 않는지 봐야 하기 때문이다. 대신 끝나면 직접 지운다.
 * batch-size를 2로 줄여 여러 번 나눠 적재되는 경로를 탄다.
 */
@SpringBootTest(properties = "datagate.upload.batch-size=2")
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetUploadServiceTest {

    private static final String CSV = """
            대여소명,station_code,rack_cnt,lat,open_date,in_use,memo
            여의도,ST-001,10,37.52,2020-01-01,true,"쉼표, 포함"
            강남,ST-002,,37.49,2021-06-30,false,"줄바꿈
            포함"
            "따옴표 ""안\""",ST-003,7,37.5,2022-12-31,TRUE,
            """;

    @Autowired
    DatasetUploadService uploadService;

    @Autowired
    DatasetService datasetService;

    @Autowired
    DatasetRepository datasetRepository;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private Tenant tenant;
    private Tenant otherTenant;
    private Dataset dataset;

    @BeforeEach
    void setUp() {
        tenant = tenantRepository.save(new Tenant("테넌트A", "upload-a", TenantPlan.FREE));
        otherTenant = tenantRepository.save(new Tenant("테넌트B", "upload-b", TenantPlan.FREE));
        dataset = datasetRepository.save(new Dataset(tenant, "대여소"));
    }

    @AfterEach
    void tearDown() {
        for (Tenant t : List.of(tenant, otherTenant)) {
            jdbcTemplate.update("DELETE r FROM data_row r JOIN dataset d ON d.id = r.dataset_id WHERE d.tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE c FROM dataset_column c JOIN dataset d ON d.id = c.dataset_id WHERE d.tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", t.getId());
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", t.getId());
        }
    }

    @Test
    @DisplayName("헤더로 컬럼을 만들고 타입·표준 컬럼명을 정해, 행을 std_name 키 JSON으로 적재한다")
    void uploads() {
        DatasetUploadResult result = upload(CSV);

        assertThat(result.datasetVersion()).isEqualTo(1);
        assertThat(result.rowCount()).isEqualTo(3);
        assertThat(result.columns()).extracting(DatasetUploadResult.Column::stdName, DatasetUploadResult.Column::dataType)
                .containsExactly(
                        tuple("col_1_nm", ColumnDataType.STRING),
                        tuple("station_cd", ColumnDataType.STRING),
                        tuple("rack_cnt", ColumnDataType.INTEGER),
                        tuple("lat", ColumnDataType.DECIMAL),
                        tuple("open_dt", ColumnDataType.DATE),
                        tuple("in_use", ColumnDataType.BOOLEAN),
                        tuple("memo", ColumnDataType.STRING));
        assertThat(result.columns().getFirst().sourceName()).isEqualTo("대여소명");

        // DB에 커밋된 값
        Map<String, Object> saved = jdbcTemplate.queryForMap(
                "SELECT row_count, dataset_version FROM dataset WHERE id = ?", dataset.getId());
        assertThat(((Number) saved.get("row_count")).longValue()).isEqualTo(3);
        assertThat(columnCount()).isEqualTo(7);
        assertThat(rowNos()).containsExactly(1L, 2L, 3L);
        assertThat(payloadValue(1, "memo")).isEqualTo("쉼표, 포함");
        assertThat(payloadValue(2, "memo")).isEqualTo("줄바꿈\n포함");
        assertThat(payloadValue(2, "rack_cnt")).isEmpty();
        assertThat(payloadValue(3, "col_1_nm")).isEqualTo("따옴표 \"안\"");
        assertThat(payloadValue(3, "in_use")).isEqualTo("TRUE"); // 값은 원본 문자열 그대로
    }

    @Test
    @DisplayName("재업로드하면 컬럼과 행을 모두 바꾸고 업무 버전을 올린다 (같은 이름 컬럼이 있어도 UNIQUE에 걸리지 않는다)")
    void reuploadReplaces() {
        upload(CSV);

        DatasetUploadResult result = upload("""
                대여소명,station_code,new_col
                마포,ST-100,x
                """);

        assertThat(result.datasetVersion()).isEqualTo(2);
        assertThat(result.rowCount()).isEqualTo(1);
        assertThat(columnCount()).isEqualTo(3);
        assertThat(rowNos()).containsExactly(1L);
        assertThat(payloadValue(1, "station_cd")).isEqualTo("ST-100");
        assertThat(jdbcTemplate.queryForObject("SELECT dataset_version FROM dataset WHERE id = ?", Integer.class, dataset.getId()))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("값 개수가 다른 행이 있으면 몇 번째 행인지 알려 주는 400이고, 기존 데이터는 그대로다")
    void columnCountMismatch() {
        upload(CSV);

        assertInvalid("""
                a,b
                1,2
                3,4
                5
                """, "3번째 데이터 행");

        assertThat(rowNos()).containsExactly(1L, 2L, 3L);
        assertThat(columnCount()).isEqualTo(7);
    }

    @Test
    @DisplayName("적재 도중 실패하면 컬럼 교체·기존 행 삭제·이미 넣은 배치까지 모두 롤백된다")
    void rollsBackWhenLoadFails() {
        upload(CSV);
        // 1차 읽기에서는 정상 2행, 2차 읽기에서는 행이 늘어난 파일 → 2차에서 배치(2행)를 넣은 뒤 실패
        AtomicInteger opened = new AtomicInteger();
        CsvInput changing = () -> {
            String body = opened.getAndIncrement() == 0 ? "a\n1\n2\n" : "a\n1\n2\n3\n";
            return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        };

        assertThatThrownBy(() -> uploadAs(tenant.getId(), dataset.getId(), changing))
                .isInstanceOf(IllegalStateException.class);

        assertThat(rowNos()).containsExactly(1L, 2L, 3L);
        assertThat(columnCount()).isEqualTo(7);
        assertThat(payloadValue(1, "station_cd")).isEqualTo("ST-001");
        assertThat(jdbcTemplate.queryForObject("SELECT dataset_version FROM dataset WHERE id = ?", Integer.class, dataset.getId()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("UTF-8 BOM은 첫 헤더에서 떼어 낸다")
    void stripsBom() {
        DatasetUploadResult result = upload("﻿id,name\n1,a\n");

        assertThat(result.columns()).extracting(DatasetUploadResult.Column::sourceName).containsExactly("id", "name");
        assertThat(result.columns()).extracting(DatasetUploadResult.Column::stdName).containsExactly("id", "name_nm");
    }

    @Test
    @DisplayName("UTF-8이 아닌 파일(EUC-KR)은 400")
    void rejectsNonUtf8() {
        byte[] eucKr = "기관명\n서울\n".getBytes(Charset.forName("EUC-KR"));

        assertThatThrownBy(() -> uploadAs(tenant.getId(), dataset.getId(), () -> new ByteArrayInputStream(eucKr)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("UTF-8");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",                       // 빈 파일
            "a,b\n",                  // 헤더만
            "a,,c\n1,2,3\n",          // 빈 헤더
            "Name,name\n1,2\n",       // 대소문자만 다른 중복 헤더
            "a,b\n\"1,2\n",           // 닫히지 않은 따옴표
    })
    @DisplayName("빈 파일·헤더만·빈 헤더·중복 헤더·깨진 따옴표는 400이고 아무것도 저장하지 않는다")
    void invalidFiles(String csv) {
        assertInvalid(csv, "");

        assertThat(columnCount()).isZero();
        assertThat(rowNos()).isEmpty();
    }

    @Test
    @DisplayName("헤더 200자는 허용하고 201자는 400")
    void headerLengthBoundary() {
        assertThat(upload("a".repeat(200) + "\n1\n").columns()).hasSize(1);

        assertInvalid("b".repeat(201) + "\n1\n", "200자");
    }

    @Test
    @DisplayName("다른 테넌트의 데이터셋이거나 없는 데이터셋이면 404")
    void notFound() {
        for (Long[] ids : new Long[][]{{otherTenant.getId(), dataset.getId()}, {tenant.getId(), 999_999L}}) {
            assertThatThrownBy(() -> uploadAs(ids[0], ids[1], input(CSV)))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        }
        assertThat(columnCount()).isZero();
    }

    @Test
    @DisplayName("TenantContext가 비어 있으면 필터가 꺼진 상태로 조회하지 않고 실패한다 (FR-03)")
    void requiresTenantContext() {
        assertThatThrownBy(() -> uploadService.upload(dataset.getId(), input(CSV)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TenantContext");
        assertThat(columnCount()).isZero();
        assertThat(rowNos()).isEmpty();
    }

    // ---------- 상태별 업로드 (FR-05) ----------

    @Test
    @DisplayName("공개된 데이터셋에 다시 올리면 데이터를 바꾸고 업무 버전을 올리며, 상태는 PUBLISHED 그대로다")
    void reuploadPublished() {
        upload(CSV);
        TenantContext.runAs(tenant.getId(), () -> datasetService.publish(dataset.getId()));

        DatasetUploadResult result = upload("id\n1\n");

        assertThat(result.datasetVersion()).isEqualTo(2);
        assertThat(rowNos()).containsExactly(1L);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM dataset WHERE id = ?", String.class, dataset.getId()))
                .isEqualTo("PUBLISHED");
    }

    @Test
    @DisplayName("폐기된 데이터셋에 올리면 409(INVALID_STATE)이고 기존 데이터는 그대로다")
    void uploadDeprecatedRejected() {
        upload(CSV);
        TenantContext.runAs(tenant.getId(), () -> datasetService.publish(dataset.getId()));
        TenantContext.runAs(tenant.getId(), () -> datasetService.deprecate(dataset.getId()));

        assertThatThrownBy(() -> upload("id\n1\n"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getCode()).isEqualTo("INVALID_STATE");
                });
        assertThat(columnCount()).isEqualTo(7);
        assertThat(rowNos()).containsExactly(1L, 2L, 3L);
        assertThat(jdbcTemplate.queryForObject("SELECT dataset_version FROM dataset WHERE id = ?", Integer.class, dataset.getId()))
                .isEqualTo(1);
    }

    // ---------- helpers ----------

    private DatasetUploadResult upload(String csv) {
        return uploadAs(tenant.getId(), dataset.getId(), input(csv));
    }

    /** 컨트롤러 요청처럼 TenantContext를 채우고 부른다 (FR-03). */
    private DatasetUploadResult uploadAs(Long tenantId, Long datasetId, CsvInput input) {
        return TenantContext.callAs(tenantId, () -> uploadService.upload(datasetId, input));
    }

    private void assertInvalid(String csv, String messagePart) {
        assertThatThrownBy(() -> upload(csv))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getCode()).isEqualTo("INVALID_CSV");
                })
                .hasMessageContaining(messagePart);
    }

    private static CsvInput input(String csv) {
        byte[] bytes = csv.getBytes(StandardCharsets.UTF_8);
        return () -> new ByteArrayInputStream(bytes);
    }

    private long columnCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM dataset_column WHERE dataset_id = ?", Long.class, dataset.getId());
    }

    private List<Long> rowNos() {
        return jdbcTemplate.queryForList("SELECT row_no FROM data_row WHERE dataset_id = ? ORDER BY row_no", Long.class, dataset.getId());
    }

    private String payloadValue(long rowNo, String key) {
        return jdbcTemplate.queryForObject(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, ?)) FROM data_row WHERE dataset_id = ? AND row_no = ?",
                String.class, "$." + key, dataset.getId(), rowNo);
    }
}
