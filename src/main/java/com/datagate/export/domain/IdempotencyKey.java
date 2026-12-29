package com.datagate.export.domain;

/**
 * 이용자가 {@code Idempotency-Key} 헤더로 보내는 요청 식별값. 같은 API 키 안에서 값이 같으면 같은 요청으로 본다.
 *
 * <p>왜 이용자가 정하나: 응답을 못 받아 다시 보낸 것인지, 새 파일을 원하는 것인지는 이용자만 안다.
 * 공백·한글은 받지 않는다. HTTP 헤더에서 앞뒤 공백이 잘리거나 문자가 깨지면 같은 값인지 알 수 없다.
 */
public record IdempotencyKey(String value) {

    public static final int MAX_LENGTH = 100;

    public IdempotencyKey {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Idempotency-Key 헤더가 필요합니다.");
        }
        if (value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Idempotency-Key는 " + MAX_LENGTH + "자 이하여야 합니다.");
        }
        if (!value.chars().allMatch(c -> c > ' ' && c < 0x7F)) {
            throw new IllegalArgumentException("Idempotency-Key에는 공백 없는 영문·숫자·기호만 쓸 수 있습니다.");
        }
    }
}
