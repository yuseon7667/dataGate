package com.datagate.apiapplication.application;

import com.datagate.apiapplication.domain.ApiApplication;
import com.datagate.apikey.domain.ApiKey;

/** 신청 목록 한 줄: 신청과 발급된 키(없으면 null). 키 원문은 없다. */
public record ApplicationView(ApiApplication application, ApiKey apiKey) {
}
