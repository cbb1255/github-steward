package com.githubsteward.web;

import com.githubsteward.github.GitHubException;
import com.githubsteward.web.StewardController.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrorHandler {
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> apiError(ApiException error) {
        return ResponseEntity.status(error.status()).body(new ApiError(error.code(), error.getMessage(), null));
    }

    @ExceptionHandler(GitHubException.class)
    public ResponseEntity<ApiError> githubError(GitHubException error) {
        var response = ResponseEntity.status(error.httpStatus());
        if (error.retryAfterSeconds() != null) {
            response.header("Retry-After", error.retryAfterSeconds().toString());
        }
        return response.body(new ApiError(error.code(), error.getMessage(), null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> invalidInput(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_INPUT", "仓库地址或请求参数格式无效", null));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    public ResponseEntity<ApiError> invalidRequest(Exception error) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("INVALID_REQUEST", "请核对请求中的必填字段和格式", null));
    }
}
