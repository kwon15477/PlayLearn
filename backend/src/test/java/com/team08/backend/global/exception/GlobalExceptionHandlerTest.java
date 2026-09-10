package com.team08.backend.global.exception;

import com.team08.backend.global.response.ErrorResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("성공: 별도 핸들러가 없는 예상치 못한 예외는 500 COMMON_500으로 응답한다")
    void handleException_unexpectedException_returns500() {
        // given
        Exception unexpected = new IllegalStateException("예상치 못한 오류");

        // when
        ResponseEntity<ErrorResponse> response = handler.handleException(unexpected);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ErrorCode.INTERNAL_SERVER_ERROR.getCode());
        assertThat(response.getBody().message()).isEqualTo(ErrorCode.INTERNAL_SERVER_ERROR.getMessage());
    }

    @Test
    @DisplayName("성공: 이미 개별 핸들러가 있는 CustomException은 catch-all이 아니라 각자의 ErrorCode로 응답한다")
    void handleCustomException_stillUsesOwnErrorCode() {
        // given
        CustomException customException = new CustomException(ErrorCode.INVALID_INPUT_VALUE);

        // when
        ResponseEntity<ErrorResponse> response = handler.handleCustomException(customException);

        // then
        assertThat(response.getStatusCode()).isEqualTo(ErrorCode.INVALID_INPUT_VALUE.getHttpStatus());
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ErrorCode.INVALID_INPUT_VALUE.getCode());
    }

    @Test
    @DisplayName("성공: @Valid 검증 실패(MethodArgumentNotValidException)는 catch-all 대신 400 INVALID_INPUT_VALUE로 응답한다")
    void handleMethodArgumentNotValidException_returns400() throws NoSuchMethodException {
        // given
        // Exception.class catch-all이 이 예외까지 가로채 500으로 응답하던 회귀 버그를 재현/방지하기 위한 테스트.
        Method dummyMethod = GlobalExceptionHandlerTest.class.getDeclaredMethod("dummyTargetMethod", String.class);
        MethodParameter methodParameter = new MethodParameter(dummyMethod, 0);
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "request");
        MethodArgumentNotValidException exception = new MethodArgumentNotValidException(methodParameter, bindingResult);

        // when
        ResponseEntity<ErrorResponse> response = handler.handleMethodArgumentNotValidException(exception);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ErrorCode.INVALID_INPUT_VALUE.getCode());
    }

    @Test
    @DisplayName("성공: @PreAuthorize 실패(AccessDeniedException)는 catch-all 대신 403 ACCESS_DENIED로 응답한다")
    void handleAccessDeniedException_returns403() {
        // given
        // Exception.class catch-all이 이 예외까지 가로채 500으로 응답하던 회귀 버그를 재현/방지하기 위한 테스트.
        AccessDeniedException exception = new AccessDeniedException("접근 거부");

        // when
        ResponseEntity<ErrorResponse> response = handler.handleAccessDeniedException(exception);

        // then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(ErrorCode.ACCESS_DENIED.getCode());
    }

    @SuppressWarnings("unused")
    private void dummyTargetMethod(String value) {
    }
}
