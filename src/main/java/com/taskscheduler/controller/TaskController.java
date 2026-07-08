package com.taskscheduler.controller;

import com.taskscheduler.dto.request.CreateTaskRequest;
import com.taskscheduler.dto.response.TaskResponse;
import com.taskscheduler.service.TaskService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

// @RestController — combines two annotations into one:
//
//   @Controller   → registers this class as a Spring MVC controller.
//                   Spring will scan for it and handle incoming HTTP requests.
//
//   @ResponseBody → every method return value is written directly to the HTTP
//                   response body as JSON (via Jackson serialization).
//                   Without this, Spring would try to find a view template instead.
//
// In ASP.NET Core terms: identical to [ApiController] on a ControllerBase class.
// The [ApiController] attribute also auto-validates models, while here we use
// @Valid explicitly on each method parameter.
//
// @RequestMapping("/api/tasks") — base URL prefix for all endpoints in this class.
//   POST   /api/tasks       → createTask
//   GET    /api/tasks       → getAllTasks
//   GET    /api/tasks/{id}  → getTaskById
//   DELETE /api/tasks/{id}  → cancelTask
//
// Like [Route("api/tasks")] at the class level in ASP.NET Core.
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService taskService;

    // Constructor injection — Spring finds the TaskService bean in the IoC container
    // and passes it here. You never call "new TaskController(...)" yourself.
    // When there is exactly ONE constructor in a class, Spring automatically uses
    // it for injection — no @Autowired annotation needed.
    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    // ─── POST /api/tasks ──────────────────────────────────────────────────────
    //
    // @PostMapping — maps HTTP POST requests on /api/tasks to this method.
    //   Equivalent to [HttpPost] in ASP.NET Core.
    //
    // @RequestBody — tells Spring to read the HTTP request body and deserialize
    //   the JSON into a CreateTaskRequest object using Jackson.
    //   Equivalent to [FromBody] in ASP.NET Core.
    //
    // @Valid — triggers Bean Validation on the CreateTaskRequest BEFORE this method runs.
    //   Spring checks all @NotBlank, @Size, @Min, @Max constraints on the DTO.
    //   If any fail → Spring throws MethodArgumentNotValidException automatically
    //   → GlobalExceptionHandler catches it → returns HTTP 400 with field errors.
    //   You never have to write if (!ModelState.IsValid) checks manually.
    //
    // ResponseEntity<TaskResponse> — wraps both the response body and the HTTP status code.
    //   ResponseEntity.status(HttpStatus.CREATED).body(response)
    //     → sets HTTP 201 Created + the TaskResponse JSON as the body.
    //   HTTP 201 is the correct REST status for resource creation (not 200 OK).
    @PostMapping
    public ResponseEntity<TaskResponse> createTask(@Valid @RequestBody CreateTaskRequest request) {
        TaskResponse response = taskService.createTask(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // ─── GET /api/tasks ───────────────────────────────────────────────────────
    //
    // @GetMapping — maps HTTP GET requests on /api/tasks (no path variable) to this method.
    //   Equivalent to [HttpGet] in ASP.NET Core.
    //
    // ResponseEntity.ok(body) is shorthand for:
    //   ResponseEntity.status(HttpStatus.OK).body(body)
    // Returns HTTP 200 with the list serialized as a JSON array.
    @GetMapping
    public ResponseEntity<List<TaskResponse>> getAllTasks() {
        return ResponseEntity.ok(taskService.getAllTasks());
    }

    // ─── GET /api/tasks/{id} ──────────────────────────────────────────────────
    //
    // @GetMapping("/{id}") — maps GET /api/tasks/{id} to this method.
    //   {id} is a URI path variable — Spring extracts it from the URL.
    //   e.g. GET /api/tasks/550e8400-e29b-41d4-a716 → id = "550e8400-e29b-41d4-a716"
    //
    // @PathVariable String id — binds the {id} URL segment to the method parameter.
    //   Spring matches by name: the {id} in the URL template → the parameter named id.
    //   Equivalent to [FromRoute] string id in ASP.NET Core.
    //
    // Error cases handled automatically by GlobalExceptionHandler:
    //   Task not found → TaskNotFoundException thrown in service → HTTP 404 returned.
    @GetMapping("/{id}")
    public ResponseEntity<TaskResponse> getTaskById(@PathVariable String id) {
        return ResponseEntity.ok(taskService.getTaskById(id));
    }

    // ─── DELETE /api/tasks/{id} ───────────────────────────────────────────────
    //
    // @DeleteMapping("/{id}") — maps HTTP DELETE /api/tasks/{id} to this method.
    //   Equivalent to [HttpDelete("{id}")] in ASP.NET Core.
    //
    // We return HTTP 200 with the updated task (not 204 No Content) because
    // we want the client to see the new state: status = "CANCELLED", new updatedAt.
    // This is a soft delete — the row stays in the database with CANCELLED status.
    //
    // Error cases handled automatically by GlobalExceptionHandler:
    //   Task not found          → TaskNotFoundException → HTTP 404
    //   Task already cancelled  → IllegalStateException → HTTP 409 Conflict
    @DeleteMapping("/{id}")
    public ResponseEntity<TaskResponse> cancelTask(@PathVariable String id) {
        return ResponseEntity.ok(taskService.cancelTask(id));
    }
}
