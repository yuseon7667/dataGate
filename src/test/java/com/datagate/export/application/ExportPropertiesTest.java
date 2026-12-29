package com.datagate.export.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExportPropertiesTest {

    private static final Path DIR = Path.of("exports");
    private static final Duration OK = Duration.ofMinutes(1);

    @Test
    @DisplayName("빠지거나 0 이하인 설정이면 앱이 뜨지 않는다")
    void rejectsInvalid() {
        assertThatCode(() -> new ExportProperties(DIR, 1, OK, OK, 5)).doesNotThrowAnyException();

        assertThatThrownBy(() -> new ExportProperties(null, 1, OK, OK, 5)).hasMessageContaining("dir");
        assertThatThrownBy(() -> new ExportProperties(Path.of(""), 1, OK, OK, 5)).hasMessageContaining("dir");
        assertThatThrownBy(() -> new ExportProperties(DIR, 0, OK, OK, 5)).hasMessageContaining("batch-size");
        assertThatThrownBy(() -> new ExportProperties(DIR, 1, Duration.ZERO, OK, 5)).hasMessageContaining("retention");
        assertThatThrownBy(() -> new ExportProperties(DIR, 1, OK, null, 5)).hasMessageContaining("processing-timeout");
        assertThatThrownBy(() -> new ExportProperties(DIR, 1, OK, OK, 0)).hasMessageContaining("max-jobs-per-key");
    }
}
