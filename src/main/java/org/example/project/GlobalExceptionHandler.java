package org.example.project;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Global exception handler.
 *
 * Returns consistent JSON error shapes so JMeter's Response Assertion
 * can reliably check the "error" field in failure cases.
 *
 * All errors follow this shape:
 *   {
 *     "status":  404,
 *     "error":   "User not found: 99",
 *     "timestamp": "2024-..."
 *   }
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  // Handles 404, 409, etc thrown from the service layer
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException ex) {
    return ResponseEntity.status(ex.getStatusCode()).body(errorBody(
        ex.getStatusCode().value(),
        ex.getReason()
    ));
  }

  // Handles @Valid failures on request bodies
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
    String message = ex.getBindingResult().getFieldErrors().stream()
        .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
        .collect(Collectors.joining(", "));

    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(errorBody(400, message));
  }

  // Catch-all
  @ExceptionHandler(Exception.class)
  public ResponseEntity<Map<String, Object>> handleGeneric(Exception ex) {
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(errorBody(500, ex.getMessage()));
  }

  private Map<String, Object> errorBody(int status, String message) {
    return Map.of(
        "status",    status,
        "error",     message != null ? message : "Unknown error",
        "timestamp", Instant.now().toString()
    );
  }
}