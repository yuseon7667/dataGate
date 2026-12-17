package com.datagate.common.error;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        return ResponseEntity.status(e.getStatus()).body(new ErrorResponse(e.getCode(), e.getMessage()));
    }

    /**
     * @PreAuthorize 거부. 처리하지 않으면 Spring Security가 본문 없는 403을 주므로,
     * 도메인 권한 거부(ForbiddenException)와 같은 형식으로 맞춘다.
     */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorResponse("FORBIDDEN", ForbiddenException.MESSAGE));
    }

    /** 요청 DTO의 Bean Validation 실패. 첫 번째 필드 오류만 알려 준다. 입력값 자체는 응답에 넣지 않는다. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException e) {
        FieldError error = e.getBindingResult().getFieldError();
        String message = error == null ? "입력값이 올바르지 않습니다." : error.getField() + ": " + error.getDefaultMessage();
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_INPUT", message));
    }

    /** JSON 형식 오류나 enum에 없는 값(예: role "SUPERUSER"). */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleNotReadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_INPUT", "요청 본문을 읽을 수 없습니다."));
    }

    /** 도메인 생성자의 검증 실패 (예: 테넌트 code 형식). */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorResponse> handleIllegalArgument(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_INPUT", e.getMessage()));
    }

    /** 동시 가입 등으로 사전 중복 검사를 통과했지만 DB UNIQUE 제약에 걸린 경우. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ErrorResponse> handleDataIntegrity(DataIntegrityViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("DUPLICATE", "이미 존재하는 값입니다."));
    }

    /** 같은 엔티티를 동시에 수정해 @Version 검사에 걸린 경우 (예: 같은 데이터셋에 동시 업로드). */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ErrorResponse> handleOptimisticLock(OptimisticLockingFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("CONFLICT", "다른 요청이 먼저 변경했습니다. 다시 시도해 주세요."));
    }

    /** spring.servlet.multipart 한도 초과. 서블릿 컨테이너가 검사하므로 MockMvc에서는 재현되지 않는다. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ErrorResponse> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(new ErrorResponse("FILE_TOO_LARGE", "업로드 파일이 허용 크기를 넘었습니다."));
    }

    /** multipart 요청이 아니거나 file 파트가 없는 경우. */
    @ExceptionHandler({MultipartException.class, MissingServletRequestPartException.class})
    ResponseEntity<ErrorResponse> handleMultipart(Exception e) {
        return ResponseEntity.badRequest().body(new ErrorResponse("INVALID_INPUT", "업로드 파일(file)이 필요합니다."));
    }
}
