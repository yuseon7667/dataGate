package com.datagate.dataset.perf;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** 비교용: rewriteBatchedStatements를 끄면 batchUpdate가 행마다 INSERT를 보낸다. 커넥션 설정이 달라 컨텍스트를 따로 띄운다. */
@TestPropertySource(properties = "spring.datasource.hikari.data-source-properties.rewriteBatchedStatements=false")
class DatasetUploadNoRewritePerfTest extends DatasetUploadPerfSupport {

    @Test
    @DisplayName("10만 행 적재: rewriteBatchedStatements=false")
    void rewriteOff() throws Exception {
        measure("rewriteBatchedStatements=false");
    }
}
