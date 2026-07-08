package com.taskscheduler.exception;

// A custom exception class for the "task not found" scenario.
//
// Why extend RuntimeException and not Exception?
//   Java has checked exceptions (must be declared with throws or caught) and
//   unchecked exceptions (RuntimeException subclasses — can be thrown anywhere).
//   In Spring applications, it's standard to use unchecked (RuntimeException)
//   exceptions for domain errors. Spring's transaction management and exception
//   handlers are designed to work with RuntimeExceptions.
//   Think of it like throwing an ApplicationException in C# — no forced catch blocks.
//
// Why a custom exception instead of just returning a 404?
//   It keeps your service layer clean. The service doesn't know about HTTP status codes —
//   that's the controller's concern. TaskService throws TaskNotFoundException, and the
//   GlobalExceptionHandler catches it and maps it to HTTP 404.
//   Clean separation of concerns — same reason you'd throw NotFoundException in
//   a C# service and let middleware handle the HTTP response.
public class TaskNotFoundException extends RuntimeException {

    // Calls the parent RuntimeException constructor with a descriptive message.
    // The message will appear in the API error response JSON.
    public TaskNotFoundException(String id) {
        super("Task not found with id: " + id);
    }
}
