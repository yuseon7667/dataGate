package com.datagate.dataset.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class DatasetStatusTest {

    @ParameterizedTest(name = "{0} → {1} : {2}")
    @CsvSource({
            "DRAFT,      DRAFT,      false",
            "DRAFT,      PUBLISHED,  true",
            "DRAFT,      DEPRECATED, false",
            "PUBLISHED,  DRAFT,      false",
            "PUBLISHED,  PUBLISHED,  false",
            "PUBLISHED,  DEPRECATED, true",
            "DEPRECATED, DRAFT,      false",
            "DEPRECATED, PUBLISHED,  false",
            "DEPRECATED, DEPRECATED, false",
    })
    @DisplayName("DRAFT → PUBLISHED → DEPRECATED만 허용한다 (3×3 전체 조합)")
    void transitionTable(DatasetStatus from, DatasetStatus to, boolean allowed) {
        assertThat(from.canTransitionTo(to)).isEqualTo(allowed);
    }
}
