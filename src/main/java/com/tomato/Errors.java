package com.tomato;

import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class Errors extends ResponseEntityExceptionHandler {
    static class ApiException extends RuntimeException {
        final HttpStatus status;
        ApiException(HttpStatus status, String message) { super(message); this.status = status; }
    }

    static Map<String, Object> body(HttpStatusCode s, String message) {
        return Map.of("error", Map.of("code", s.value(), "message", message));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Object> api(ApiException e) {
        return ResponseEntity.status(e.status).body(body(e.status, e.getMessage()));
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    ResponseEntity<Object> duplicate() {
        return api(new ApiException(HttpStatus.CONFLICT, "Already exists"));
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object b, HttpHeaders h,
                                                             HttpStatusCode s, WebRequest r) {
        return new ResponseEntity<>(body(s, "Invalid request"), h, s);
    }
}
