package com.datagate.dataset.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.error.ForbiddenException;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetStatus;
import com.datagate.dataset.infra.DatasetRepository;
import com.datagate.member.domain.MemberRole;
import com.datagate.tenant.infra.TenantRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 데이터셋 생성·CSV 업로드 API (FR-04), 상태 전이 API (FR-05), 목록 API (NFR-02). 가입·로그인·회원 추가 API로 실제 토큰을 받아 역할별로 요청한다.
 * 각 테스트는 @Transactional로 끝나면 롤백된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class DatasetControllerTest {

    private static final String PASSWORD = "password1234";
    private static final String TENANT_CODE = "acme";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    DatasetRepository datasetRepository;

    /** acme 테넌트의 역할별 토큰 */
    private final Map<MemberRole, String> tokens = new EnumMap<>(MemberRole.class);

    @BeforeEach
    void setUp() throws Exception {
        signup(TENANT_CODE, "owner@acme.io");
        String owner = login(TENANT_CODE, "owner@acme.io");
        tokens.put(MemberRole.OWNER, owner);
        addMember(owner, "admin@acme.io", MemberRole.ADMIN);
        addMember(owner, "viewer@acme.io", MemberRole.VIEWER);
        tokens.put(MemberRole.ADMIN, login(TENANT_CODE, "admin@acme.io"));
        tokens.put(MemberRole.VIEWER, login(TENANT_CODE, "viewer@acme.io"));
    }

    @ParameterizedTest(name = "{0}은 데이터셋을 만들 수 있다")
    @EnumSource(value = MemberRole.class, names = {"OWNER", "ADMIN"})
    @DisplayName("OWNER와 ADMIN은 DRAFT 데이터셋을 만들고, 요청자 테넌트에 소속된다")
    void ownerAndAdminCanCreate(MemberRole role) throws Exception {
        String response = createDataset(tokens.get(role), "  따릉이 대여소 ")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.datasetId").isNumber())
                .andExpect(jsonPath("$.name").value("따릉이 대여소"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.datasetVersion").value(1))
                .andReturn().getResponse().getContentAsString();

        Long datasetId = ((Number) JsonPath.read(response, "$.datasetId")).longValue();
        Dataset saved = datasetRepository.findById(datasetId).orElseThrow();
        Long acmeId = tenantRepository.findByCode(TENANT_CODE).orElseThrow().getId();
        assertThat(saved.getTenant().getId()).isEqualTo(acmeId);
        assertThat(saved.getStatus()).isEqualTo(DatasetStatus.DRAFT);
        assertThat(saved.getColumns()).isEmpty();
    }

    @Test
    @DisplayName("VIEWER가 데이터셋을 만들면 403이고 저장되지 않는다")
    void viewerForbidden() throws Exception {
        createDataset(tokens.get(MemberRole.VIEWER), "보기 전용")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value(ForbiddenException.MESSAGE));

        assertThat(datasetRepository.count()).isZero();
    }

    @Test
    @DisplayName("토큰이 없거나 위조되면 401")
    void unauthorized() throws Exception {
        mockMvc.perform(post("/api/datasets").contentType(MediaType.APPLICATION_JSON).content(body("x")))
                .andExpect(status().isUnauthorized());
        createDataset("not.a.jwt", "x").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("같은 테넌트에 대소문자만 다른 이름이 있으면 409")
    void duplicateNameIgnoringCase() throws Exception {
        createDataset(tokens.get(MemberRole.OWNER), "Sales").andExpect(status().isCreated());

        createDataset(tokens.get(MemberRole.ADMIN), " sales ")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE"));
    }

    @Test
    @DisplayName("다른 테넌트에 같은 이름이 있어도 만들 수 있다")
    void sameNameInOtherTenant() throws Exception {
        createDataset(tokens.get(MemberRole.OWNER), "Sales").andExpect(status().isCreated());
        signup("globex", "owner@globex.io");

        createDataset(login("globex", "owner@globex.io"), "Sales").andExpect(status().isCreated());
    }

    @Test
    @DisplayName("이름 200자는 허용하고, 201자·빈 값·공백만 있는 값·name 누락은 400")
    void nameValidation() throws Exception {
        String owner = tokens.get(MemberRole.OWNER);
        createDataset(owner, "a".repeat(200)).andExpect(status().isCreated());

        createDataset(owner, "b".repeat(201))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        createDataset(owner, "").andExpect(status().isBadRequest());
        createDataset(owner, "   ").andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/datasets").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    // ---------- CSV 업로드 ----------

    @ParameterizedTest(name = "{0}은 CSV를 올릴 수 있다")
    @EnumSource(value = MemberRole.class, names = {"OWNER", "ADMIN"})
    @DisplayName("OWNER와 ADMIN이 CSV를 올리면 200과 컬럼·행 수를 돌려준다")
    void upload(MemberRole role) throws Exception {
        Long datasetId = createdDatasetId("업로드");

        upload(tokens.get(role), datasetId, csvFile("기관명,reg_date\n서울,2026-12-17\n부산,2026-12-18\n"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetId").value(datasetId))
                .andExpect(jsonPath("$.datasetVersion").value(1))
                .andExpect(jsonPath("$.rowCount").value(2))
                .andExpect(jsonPath("$.columns[0].sourceName").value("기관명"))
                .andExpect(jsonPath("$.columns[0].stdName").value("col_1_nm"))
                .andExpect(jsonPath("$.columns[1].stdName").value("reg_dt"))
                .andExpect(jsonPath("$.columns[1].dataType").value("DATE"))
                .andExpect(jsonPath("$.elapsedMs").isNumber());
    }

    @Test
    @DisplayName("VIEWER가 CSV를 올리면 403")
    void uploadViewerForbidden() throws Exception {
        Long datasetId = createdDatasetId("업로드");

        upload(tokens.get(MemberRole.VIEWER), datasetId, csvFile("a\n1\n"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    @DisplayName("토큰 없이 CSV를 올리면 401")
    void uploadUnauthorized() throws Exception {
        Long datasetId = createdDatasetId("업로드");

        mockMvc.perform(multipart("/api/datasets/{id}/upload", datasetId).file(csvFile("a\n1\n")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("다른 테넌트의 데이터셋에 올리면 존재를 숨기려고 404")
    void uploadOtherTenantNotFound() throws Exception {
        Long datasetId = createdDatasetId("업로드");
        signup("globex", "owner@globex.io");

        upload(login("globex", "owner@globex.io"), datasetId, csvFile("a\n1\n"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("빈 파일, file 파트 누락, 형식 오류 CSV는 400")
    void uploadBadRequest() throws Exception {
        String owner = tokens.get(MemberRole.OWNER);
        Long datasetId = createdDatasetId("업로드");

        upload(owner, datasetId, csvFile(""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CSV"));
        mockMvc.perform(multipart("/api/datasets/{id}/upload", datasetId).header("Authorization", "Bearer " + owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        upload(owner, datasetId, csvFile("a,b\n1\n"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CSV"))
                .andExpect(jsonPath("$.message").value(containsString("1번째 데이터 행")));
    }

    // ---------- 상태 전이 (FR-05) ----------

    @ParameterizedTest(name = "{0}은 공개·폐기할 수 있다")
    @EnumSource(value = MemberRole.class, names = {"OWNER", "ADMIN"})
    @DisplayName("OWNER와 ADMIN은 적재된 데이터셋을 공개하고 폐기할 수 있다")
    void publishAndDeprecate(MemberRole role) throws Exception {
        Long datasetId = uploadedDatasetId("공개");

        changeStatus(tokens.get(role), datasetId, "publish")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetId").value(datasetId))
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.datasetVersion").value(1));
        assertThat(datasetRepository.findById(datasetId).orElseThrow().getStatus()).isEqualTo(DatasetStatus.PUBLISHED);

        changeStatus(tokens.get(role), datasetId, "deprecate")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEPRECATED"));
        assertThat(datasetRepository.findById(datasetId).orElseThrow().getStatus()).isEqualTo(DatasetStatus.DEPRECATED);
    }

    @Test
    @DisplayName("VIEWER가 공개·폐기하면 403이고 상태가 바뀌지 않는다")
    void changeStatusViewerForbidden() throws Exception {
        Long draftId = uploadedDatasetId("초안");
        Long publishedId = uploadedDatasetId("공개됨");
        changeStatus(tokens.get(MemberRole.OWNER), publishedId, "publish").andExpect(status().isOk());

        changeStatus(tokens.get(MemberRole.VIEWER), draftId, "publish")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        changeStatus(tokens.get(MemberRole.VIEWER), publishedId, "deprecate")
                .andExpect(status().isForbidden());

        assertThat(datasetRepository.findById(draftId).orElseThrow().getStatus()).isEqualTo(DatasetStatus.DRAFT);
        assertThat(datasetRepository.findById(publishedId).orElseThrow().getStatus()).isEqualTo(DatasetStatus.PUBLISHED);
    }

    @Test
    @DisplayName("토큰 없이 공개·폐기하면 401")
    void changeStatusUnauthorized() throws Exception {
        Long datasetId = uploadedDatasetId("공개");

        mockMvc.perform(post("/api/datasets/{id}/publish", datasetId)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/datasets/{id}/deprecate", datasetId)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("다른 테넌트의 데이터셋이나 없는 데이터셋을 공개·폐기하면 404")
    void changeStatusNotFound() throws Exception {
        Long datasetId = uploadedDatasetId("공개");
        signup("globex", "owner@globex.io");
        String globexOwner = login("globex", "owner@globex.io");

        changeStatus(globexOwner, datasetId, "publish")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        changeStatus(globexOwner, datasetId, "deprecate").andExpect(status().isNotFound());
        changeStatus(tokens.get(MemberRole.OWNER), 999_999L, "publish").andExpect(status().isNotFound());

        assertThat(datasetRepository.findById(datasetId).orElseThrow().getStatus()).isEqualTo(DatasetStatus.DRAFT);
    }

    @Test
    @DisplayName("허용 안 된 전이(DRAFT 폐기, 재공개, 폐기 후 공개)는 409 INVALID_STATE")
    void invalidTransitionConflict() throws Exception {
        String owner = tokens.get(MemberRole.OWNER);
        Long datasetId = uploadedDatasetId("전이");

        changeStatus(owner, datasetId, "deprecate")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));

        changeStatus(owner, datasetId, "publish").andExpect(status().isOk());
        changeStatus(owner, datasetId, "publish")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));

        changeStatus(owner, datasetId, "deprecate").andExpect(status().isOk());
        changeStatus(owner, datasetId, "publish").andExpect(status().isConflict());
        changeStatus(owner, datasetId, "deprecate").andExpect(status().isConflict());
    }

    @Test
    @DisplayName("데이터를 올리지 않은 데이터셋을 공개하면 409이고 DRAFT로 남는다")
    void publishEmptyConflict() throws Exception {
        Long datasetId = createdDatasetId("빈 데이터셋");

        changeStatus(tokens.get(MemberRole.OWNER), datasetId, "publish")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(datasetRepository.findById(datasetId).orElseThrow().getStatus()).isEqualTo(DatasetStatus.DRAFT);
    }

    @Test
    @DisplayName("폐기된 데이터셋에 CSV를 올리면 409")
    void uploadDeprecatedConflict() throws Exception {
        String owner = tokens.get(MemberRole.OWNER);
        Long datasetId = uploadedDatasetId("폐기");
        changeStatus(owner, datasetId, "publish").andExpect(status().isOk());
        changeStatus(owner, datasetId, "deprecate").andExpect(status().isOk());

        upload(owner, datasetId, csvFile("a\n1\n"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
    }

    // ---------- 목록 (NFR-02) ----------

    @ParameterizedTest(name = "{0}은 목록을 볼 수 있다")
    @EnumSource(value = MemberRole.class, names = {"OWNER", "ADMIN", "VIEWER"})
    @DisplayName("목록: 모든 역할 200. 기본 page 0·size 20, 최근 생성 순, 컬럼은 ordinal 순서")
    void list(MemberRole role) throws Exception {
        Long draft = createdDatasetId("빈 데이터셋");
        Long uploaded = createdDatasetId("대여소");
        upload(tokens.get(MemberRole.OWNER), uploaded, csvFile("대여소명,설치일\n강남,2024-01-02\n"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/datasets").header("Authorization", "Bearer " + tokens.get(role)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].datasetId").value(uploaded))
                .andExpect(jsonPath("$.content[0].name").value("대여소"))
                .andExpect(jsonPath("$.content[0].status").value("DRAFT"))
                .andExpect(jsonPath("$.content[0].datasetVersion").value(1))
                .andExpect(jsonPath("$.content[0].rowCount").value(1))
                .andExpect(jsonPath("$.content[0].createdAt").isNotEmpty())
                .andExpect(jsonPath("$.content[0].columns.length()").value(2))
                .andExpect(jsonPath("$.content[0].columns[0].ordinalPosition").value(1))
                .andExpect(jsonPath("$.content[0].columns[1].stdName").value(containsString("_dt")))
                .andExpect(jsonPath("$.content[0].columns[1].dataType").value("DATE"))
                .andExpect(jsonPath("$.content[0].columns[0].sourceName").doesNotExist())
                .andExpect(jsonPath("$.content[1].datasetId").value(draft))
                .andExpect(jsonPath("$.content[1].columns.length()").value(0))
                .andExpect(jsonPath("$.content[0].tenant").doesNotExist());
    }

    @Test
    @DisplayName("목록: page·size를 지정하면 그 페이지를 준다")
    void listPaging() throws Exception {
        Long first = createdDatasetId("첫째");
        createdDatasetId("둘째");

        mockMvc.perform(get("/api/datasets").param("page", "1").param("size", "1")
                        .header("Authorization", "Bearer " + tokens.get(MemberRole.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.content[0].datasetId").value(first));
    }

    @Test
    @DisplayName("목록: 토큰이 없으면 401")
    void listUnauthorized() throws Exception {
        mockMvc.perform(get("/api/datasets")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest(name = "page={0}, size={1}")
    @CsvSource({"-1, 20", "0, 0", "0, 101"})
    @DisplayName("목록: page 음수, size 0·101은 400")
    void listInvalidPaging(String page, String size) throws Exception {
        mockMvc.perform(get("/api/datasets").param("page", page).param("size", size)
                        .header("Authorization", "Bearer " + tokens.get(MemberRole.OWNER)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    @DisplayName("목록: size 100(최대)은 허용")
    void listMaxSize() throws Exception {
        mockMvc.perform(get("/api/datasets").param("size", "100")
                        .header("Authorization", "Bearer " + tokens.get(MemberRole.OWNER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(100));
    }

    // ---------- 단건 조회 (FR-03) ----------

    @ParameterizedTest(name = "{0}은 단건 조회를 할 수 있다")
    @EnumSource(value = MemberRole.class, names = {"OWNER", "ADMIN", "VIEWER"})
    @DisplayName("단건 조회: 모든 역할 200. 컬럼에 원본 헤더(sourceName)와 표준명(stdName)을 ordinal 순서로 준다")
    void getDetail(MemberRole role) throws Exception {
        Long datasetId = createdDatasetId("대여소");
        upload(tokens.get(MemberRole.OWNER), datasetId, csvFile("대여소명,설치일\n강남,2024-01-02\n"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/datasets/{id}", datasetId).header("Authorization", "Bearer " + tokens.get(role)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetId").value(datasetId))
                .andExpect(jsonPath("$.name").value("대여소"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.datasetVersion").value(1))
                .andExpect(jsonPath("$.rowCount").value(1))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.columns.length()").value(2))
                .andExpect(jsonPath("$.columns[0].ordinalPosition").value(1))
                .andExpect(jsonPath("$.columns[0].sourceName").value("대여소명"))
                .andExpect(jsonPath("$.columns[1].sourceName").value("설치일"))
                .andExpect(jsonPath("$.columns[1].stdName").value(containsString("_dt")))
                .andExpect(jsonPath("$.columns[1].dataType").value("DATE"))
                .andExpect(jsonPath("$.tenant").doesNotExist());
    }

    @Test
    @DisplayName("단건 조회: 컬럼이 없는 DRAFT 데이터셋은 빈 컬럼 목록")
    void getDetailWithoutColumns() throws Exception {
        Long datasetId = createdDatasetId("빈 데이터셋");

        mockMvc.perform(get("/api/datasets/{id}", datasetId)
                        .header("Authorization", "Bearer " + tokens.get(MemberRole.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rowCount").value(0))
                .andExpect(jsonPath("$.columns.length()").value(0));
    }

    @Test
    @DisplayName("단건 조회: 토큰이 없으면 401, 다른 테넌트·없는 ID는 404")
    void getDetailErrors() throws Exception {
        Long datasetId = createdDatasetId("우리 것");
        mockMvc.perform(get("/api/datasets/{id}", datasetId)).andExpect(status().isUnauthorized());

        signup("globex", "owner@globex.io");
        String otherTenant = login("globex", "owner@globex.io");
        mockMvc.perform(get("/api/datasets/{id}", datasetId).header("Authorization", "Bearer " + otherTenant))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(get("/api/datasets/{id}", 999_999_999L)
                        .header("Authorization", "Bearer " + tokens.get(MemberRole.OWNER)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ---------- helpers ----------

    private Long uploadedDatasetId(String name) throws Exception {
        Long datasetId = createdDatasetId(name);
        upload(tokens.get(MemberRole.OWNER), datasetId, csvFile("a\n1\n")).andExpect(status().isOk());
        return datasetId;
    }

    private ResultActions changeStatus(String token, Long datasetId, String action) throws Exception {
        return mockMvc.perform(post("/api/datasets/{id}/" + action, datasetId)
                .header("Authorization", "Bearer " + token));
    }

    private Long createdDatasetId(String name) throws Exception {
        String response = createDataset(tokens.get(MemberRole.OWNER), name)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.datasetId")).longValue();
    }

    private ResultActions upload(String token, Long datasetId, MockMultipartFile file) throws Exception {
        return mockMvc.perform(multipart("/api/datasets/{id}/upload", datasetId)
                .file(file)
                .header("Authorization", "Bearer " + token));
    }

    private static MockMultipartFile csvFile(String content) {
        return new MockMultipartFile("file", "data.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    private void signup(String tenantCode, String email) throws Exception {
        String body = """
                {"tenantName":"테스트 테넌트","tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantCode, email, PASSWORD);
        mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    private String login(String tenantCode, String email) throws Exception {
        String body = """
                {"tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantCode, email, PASSWORD);
        String response = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.accessToken");
    }

    private void addMember(String token, String email, MemberRole role) throws Exception {
        String body = """
                {"email":"%s","password":"%s","role":"%s"}
                """.formatted(email, PASSWORD, role.name());
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    private ResultActions createDataset(String token, String name) throws Exception {
        return mockMvc.perform(post("/api/datasets")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(name)));
    }

    private static String body(String name) {
        return """
                {"name":"%s"}
                """.formatted(name);
    }
}
