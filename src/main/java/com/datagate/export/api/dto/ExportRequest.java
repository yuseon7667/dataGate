package com.datagate.export.api.dto;

import com.datagate.export.domain.ExportFormat;
import jakarta.validation.constraints.NotNull;

/** @param format CSV 또는 ZIP */
public record ExportRequest(@NotNull(message = "CSV 또는 ZIP이어야 합니다.") ExportFormat format) {
}
