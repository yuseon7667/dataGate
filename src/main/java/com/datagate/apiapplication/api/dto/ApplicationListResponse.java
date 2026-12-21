package com.datagate.apiapplication.api.dto;

import com.datagate.apiapplication.application.ApplicationView;
import org.springframework.data.domain.Page;

import java.util.List;

/** 활용 신청 목록. PageImpl을 그대로 직렬화하지 않고 형식을 직접 정한다 (DatasetListResponse와 같은 이유). */
public record ApplicationListResponse(
        List<ApplicationResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {

    public static ApplicationListResponse from(Page<ApplicationView> page) {
        return new ApplicationListResponse(page.getContent().stream().map(ApplicationResponse::from).toList(),
                page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages(), page.hasNext());
    }
}
