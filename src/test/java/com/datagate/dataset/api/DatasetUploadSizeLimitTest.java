package com.datagate.dataset.api;

import com.datagate.TestcontainersConfiguration;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 업로드 크기 한도(spring.servlet.multipart) 초과 시 413.
 *
 * <p>한도는 서블릿 컨테이너(Tomcat)가 multipart를 해석할 때 검사해서 MockMvc로는 재현되지 않는다. 그래서 실제 서버를 띄우고 HTTP로 보낸다.
 * 50MB를 실제로 보내면 느리고 Tomcat이 본문을 다 읽지 않고 연결을 끊을 수 있어, 이 테스트에서만 한도를 1KB로 낮춰 같은 경로를 확인한다.
 * 실제 서버라 데이터가 커밋되므로 끝나면 직접 지운다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.servlet.multipart.max-file-size=1KB",
        "spring.servlet.multipart.max-request-size=1KB"
})
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetUploadSizeLimitTest {

    private static final String TENANT_CODE = "size-limit";
    private static final String BOUNDARY = "----datagate-test-boundary";
    /** 업로드 크기 검사는 컨트롤러보다 먼저라, 없는 데이터셋 ID여도 한도 안이면 404, 넘으면 413이 나온다 */
    private static final long MISSING_DATASET_ID = 999_999L;

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private final HttpClient http = HttpClient.newHttpClient();
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        post("/api/auth/signup", """
                {"tenantName":"한도 테스트","tenantCode":"%s","email":"owner@size.io","password":"password1234"}
                """.formatted(TENANT_CODE));
        HttpResponse<String> login = post("/api/auth/login", """
                {"tenantCode":"%s","email":"owner@size.io","password":"password1234"}
                """.formatted(TENANT_CODE));
        token = JsonPath.read(login.body(), "$.accessToken");
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE m FROM member m JOIN tenant t ON t.id = m.tenant_id WHERE t.code = ?", TENANT_CODE);
        jdbcTemplate.update("DELETE FROM tenant WHERE code = ?", TENANT_CODE);
    }

    @Test
    @DisplayName("한도 안이면 업로드 단계를 지나 컨트롤러까지 가고(없는 데이터셋 404), 한도를 넘으면 413")
    void exceedsLimit() throws Exception {
        HttpResponse<String> small = uploadBytes(500);
        assertThat(small.statusCode()).isEqualTo(404);

        HttpResponse<String> large = uploadBytes(2048);
        assertThat(large.statusCode()).isEqualTo(413);
        assertThat((String) JsonPath.read(large.body(), "$.code")).isEqualTo("FILE_TOO_LARGE");
    }

    private HttpResponse<String> uploadBytes(int size) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"data.csv\"\r\n"
                + "Content-Type: text/csv\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("a\n" + "1\n".repeat(size / 2)).getBytes(StandardCharsets.UTF_8), 0, size);
        body.write(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder(uri("/api/datasets/" + MISSING_DATASET_ID + "/upload"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path + " " + response.body()).isBetween(200, 299);
        return response;
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
