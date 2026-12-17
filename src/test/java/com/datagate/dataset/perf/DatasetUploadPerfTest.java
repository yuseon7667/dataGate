package com.datagate.dataset.perf;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 운영 설정(rewriteBatchedStatements=true)으로 10만 행 적재 시간을 배치 크기별로 잰다. */
class DatasetUploadPerfTest extends DatasetUploadPerfSupport {

    @Test
    @DisplayName("10만 행 적재: rewriteBatchedStatements=true")
    void rewriteOn() throws Exception {
        measure("rewriteBatchedStatements=true");
    }
}
