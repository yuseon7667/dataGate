package com.datagate.apikey.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * API 키 원문 생성과 해시 (FR-07). 형식: {@code dg_<식별 8자>_<비밀 43자>}.
 *
 * <ul>
 *   <li>식별 8자(소문자·숫자): prefix({@code dg_xxxxxxxx})로 저장해 화면에서 어떤 키인지 구분한다. 비밀이 아니다</li>
 *   <li>비밀: {@link SecureRandom} 32바이트를 Base64URL(패딩 없음)로 쓴 43자. 예측할 수 없는 난수여야 하므로 Random이 아니라 SecureRandom</li>
 * </ul>
 *
 * <p>저장은 원문 전체의 SHA-256 hex만 한다. 비밀번호처럼 bcrypt를 쓰지 않는 이유: 키가 충분히 긴 난수라 사전 대입이 의미 없고,
 * bcrypt는 솔트 때문에 같은 원문도 해시가 매번 달라 요청 키의 해시로 UNIQUE 인덱스 조회(FR-08 인증)를 할 수 없다.
 */
public final class ApiKeyGenerator {

    public static final String PREFIX_HEAD = "dg_";
    static final int ID_LENGTH = 8;
    static final int SECRET_BYTES = 32;
    private static final char[] ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private final SecureRandom random;

    public ApiKeyGenerator() {
        this(new SecureRandom());
    }

    ApiKeyGenerator(SecureRandom random) {
        this.random = random;
    }

    public GeneratedApiKey generate() {
        StringBuilder id = new StringBuilder(ID_LENGTH);
        for (int i = 0; i < ID_LENGTH; i++) {
            id.append(ID_ALPHABET[random.nextInt(ID_ALPHABET.length)]);
        }
        byte[] secret = new byte[SECRET_BYTES];
        random.nextBytes(secret);

        String prefix = PREFIX_HEAD + id;
        String raw = prefix + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return new GeneratedApiKey(raw, prefix, hash(raw));
    }

    /** 원문 전체의 SHA-256 hex (소문자 64자). FR-08 인증에서도 요청 키를 이것으로 해시해 찾는다. */
    public static String hash(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 쓸 수 없습니다.", e); // 모든 JDK에 있어야 하는 알고리즘
        }
    }

    /** 생성한 키. 원문은 발급 응답에만 쓰고 저장하지 않는다. toString에 원문을 넣지 않는다(로그 노출 방지). */
    public record GeneratedApiKey(String raw, String prefix, String hash) {
        @Override
        public String toString() {
            return "GeneratedApiKey[prefix=" + prefix + ", raw=***]";
        }
    }
}
