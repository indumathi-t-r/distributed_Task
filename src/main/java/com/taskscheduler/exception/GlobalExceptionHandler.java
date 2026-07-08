package com.taskscheduler.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

// @RestControllerAdvice is a combination of @ControllerAdvice + @ResponseBody.
//
// @ControllerAdvice — makes this class an AOP (Aspect-Oriented Programming) interceptor
//   that applies to ALL @RestController classes in your application.
//   Without this, each controller would need its own try/catch blocks everywhere.
//
// @ResponseBody — means every method in this class returns a response body (JSON),
//   not a view name.
//
// Together: when any exception is thrown from any controller or service,
// Spring checks if this handler has a matching @ExceptionHandler method.
// If yes, it runs that method and returns its response instead of Spring's
// default ugly error JSON.
//
// This is the equivalent of middleware exception handling in ASP.NET Core
// (app.UseExceptionHandler() or a custom IExceptionFilter).
@RestControllerAdvice
public class GlobalExceptionHandler {

    // @ExceptionHandler(TaskNotFoundException.class)
    //   Tells Spring: "when a TaskNotFoundException is thrown anywhere, call this method."
    //   Spring passes the thrown exception as the method argument automatically.
    //   You can have one @ExceptionHandler per exception type.
    @ExceptionHandler(TaskNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleTaskNotFound(TaskNotFoundException ex) {
        // Build a structured error response body as a Map (will serialize to JSON).
        Map<String, Object> error = new HashMap<>();
        error.put("timestamp", LocalDateTime.now());
        error.put("status", 404);
        error.put("error", "Not Found");
        error.put("message", ex.getMessage()); // "Task not found with id: abc-123"

        // ResponseEntity<T> wraps a response body + HTTP status code.
        //   .status(HttpStatus.NOT_FOUND) → sets HTTP 404
        //   .body(error)                 → sets the JSON response body
        // Like returning NotFound(error) in ASP.NET Core.
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error);
    }

    // Handles validation failures from @Valid on request bodies.
    // Spring throws MethodArgumentNotValidException when @NotBlank, @Size, etc. fail.
    // Without this handler, Spring returns a generic 400 with Spring's internal format.
    // With this, you get a clean structured response showing exactly which fields failed.
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidationErrors(MethodArgumentNotValidException ex) {
        // getBindingResult().getAllErrors() returns a list of constraint violations.
        // Each violation is on a specific field with a message.
        Map<String, String> fieldErrors = new HashMap<>();
        ex.getBindingResult().getAllErrors().forEach(error -> {
            // Cast to FieldError to get the specific field name that failed validation.
            String field = ((FieldError) error).getField();
            String message = error.getDefaultMessage(); // The message from @NotBlank(message="...")
            fieldErrors.put(field, message);
        });

        Map<String, Object> response = new HashMap<>();
        response.put("timestamp", LocalDateTime.now());
        response.put("status", 400);
        response.put("error", "Validation Failed");
        response.put("errors", fieldErrors); // e.g., { "taskName": "Task name is required" }

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    // Handles business rule violations like "cannot cancel an already-cancelled task."
    // The service throws new IllegalStateException("...") and this maps it to HTTP 409.
    // 409 Conflict = the request is valid but conflicts with current state.
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleConflict(IllegalStateException ex) {
        Map<String, Object> error = new HashMap<>();
        error.put("timestamp", LocalDateTime.now());
        error.put("status", 409);
        error.put("error", "Conflict");
        error.put("message", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(error);
    }
}
