package com.datagate.openapi.domain;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Open API 행 조회의 다음 페이지 위치 (FR-08, 결정 7·B-B). 이용자에게는 불투명한 문자열로 준다.
 *
 * <p>keyset(커서) 페이징: "몇 번째 페이지"(offset) 대신 "마지막으로 본 row_no 다음부터"로 읽는다.
 * offset은 뒤 페이지로 갈수록 앞 행을 세며 건너뛰느라 느려지지만, keyset은 PK {@code (dataset_id, row_no)} 범위를 바로 찾는다.
 *
 * <p>내용은 {@code v{datasetVersion}:{lastRowNo}}를 Base64URL로 쓴 것. 서명하지 않는다: 조작해도 키의 데이터셋 안에서 시작 위치만 바뀐다.
 * 데이터셋 버전을 담아, 페이지를 넘기는 사이 재업로드되면 섞인 결과 대신 409를 준다.
 *
 * @param datasetVersion 커서를 만든 시점의 데이터셋 업무 버전 (1 이상)
 * @param lastRowNo      앞 페이지의 마지막 row_no (1 이상). 다음 페이지는 이보다 큰 row_no부터
 */
public record RowCursor(int datasetVersion, long lastRowNo) {

    /** 정상 커서는 20자 안팎. 큰 입력을 디코딩하지 않도록 길이를 먼저 막는다. */
    static final int MAX_ENCODED_LENGTH = 64;
    static final String INVALID_MESSAGE = "cursor가 올바르지 않습니다.";
    private static final Pattern FORMAT = Pattern.compile("v(\\d{1,9}):(\\d{1,18})");

    public RowCursor {
        if (datasetVersion < 1 || lastRowNo < 1) {
            throw new IllegalArgumentException(INVALID_MESSAGE);
        }
    }

    public String encode() {
        String plain = "v" + datasetVersion + ":" + lastRowNo;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * @throws IllegalArgumentException 형식이 틀림 (400 INVALID_INPUT). 입력값은 메시지에 넣지 않는다
     */
    public static RowCursor decode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.length() > MAX_ENCODED_LENGTH) {
            throw new IllegalArgumentException(INVALID_MESSAGE);
        }
        String plain;
        try {
            plain = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.US_ASCII);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(INVALID_MESSAGE);
        }
        Matcher matcher = FORMAT.matcher(plain);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(INVALID_MESSAGE);
        }
        return new RowCursor(Integer.parseInt(matcher.group(1)), Long.parseLong(matcher.group(2)));
    }
}
