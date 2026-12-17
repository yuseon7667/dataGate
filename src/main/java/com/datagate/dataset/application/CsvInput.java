package com.datagate.dataset.application;

import java.io.IOException;
import java.io.InputStream;

/**
 * 업로드된 CSV를 처음부터 다시 여는 방법. 업로드는 파일을 두 번 읽으므로(1차 검증·타입 판단, 2차 적재) 스트림이 아니라 여는 방법을 받는다.
 * 컨트롤러는 {@code multipartFile::getInputStream}을 넘긴다. 서비스가 웹 계층 타입(MultipartFile)에 의존하지 않게 하려고 둔 인터페이스다.
 */
@FunctionalInterface
public interface CsvInput {

    InputStream open() throws IOException;
}
