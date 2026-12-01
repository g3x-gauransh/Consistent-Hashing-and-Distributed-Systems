package org.example.project;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * REST controller exposing User CRUD endpoints.
 *
 * Endpoints summary (all under /api/users):
 *
 *   GET    /api/users            → list all users         (20ms simulated latency)
 *   GET    /api/users/{id}       → get one user           (10ms)
 *   POST   /api/users            → create user            (50ms)
 *   PUT    /api/users/{id}       → update user            (40ms)
 *   DELETE /api/users/{id}       → delete user            (30ms)
 *
 * Extra endpoints for JMeter convenience:
 *   GET    /api/users/count      → total user count       (no delay, use for assertions)
 *   DELETE /api/users/reset      → wipe all users         (use in setUp thread group)
 *   GET    /api/health           → simple health check    (no delay, use for warmup)
 */
@RestController
@RequestMapping("/api")
public class UserController {

  private final UserService service;

  public UserController(UserService service) {
    this.service = service;
  }

  // ── GET all ───────────────────────────────────────────────────────────────

  @GetMapping("/users")
  public ResponseEntity<List<User>> getAllUsers() {
    return ResponseEntity.ok(service.getAllUsers());
  }

  // ── GET one ───────────────────────────────────────────────────────────────

  @GetMapping("/users/{id}")
  public ResponseEntity<User> getUserById(@PathVariable Long id) {
    return ResponseEntity.ok(service.getUserById(id));
  }

  // ── POST create ───────────────────────────────────────────────────────────

  @PostMapping("/users")
  public ResponseEntity<User> createUser(@Valid @RequestBody User user) {
    return ResponseEntity.status(HttpStatus.CREATED).body(service.createUser(user));
  }

  // ── PUT update ────────────────────────────────────────────────────────────

  @PutMapping("/users/{id}")
  public ResponseEntity<User> updateUser(@PathVariable Long id,
                                         @Valid @RequestBody User user) {
    return ResponseEntity.ok(service.updateUser(id, user));
  }

  // ── DELETE one ────────────────────────────────────────────────────────────

  @DeleteMapping("/users/{id}")
  public ResponseEntity<Void> deleteUser(@PathVariable Long id) {
    service.deleteUser(id);
    return ResponseEntity.noContent().build();
  }

  // =========================================================================
  //  JMeter convenience endpoints
  // =========================================================================

  /**
   * GET /api/users/count
   *
   * Returns a simple JSON count. Use this in JMeter as a Response Assertion
   * target — after a load test that created N users, assert count == N.
   * No artificial delay so it doesn't skew latency measurements.
   */
  @GetMapping("/users/count")
  public ResponseEntity<Map<String, Long>> getUserCount() {
    return ResponseEntity.ok(Map.of("count", service.getAllUsers().size() + 0L));
  }

  /**
   * DELETE /api/users/reset
   *
   * Wipes all users. Use in a JMeter setUp Thread Group before each test
   * run so every scenario starts from a clean state.
   */
  @DeleteMapping("/users/reset")
  public ResponseEntity<Map<String, String>> resetUsers() {
    // Direct repo call intentional — bypass service delays for reset
    service.getAllUsers().forEach(u -> service.deleteUser(u.getId()));
    return ResponseEntity.ok(Map.of("status", "all users deleted"));
  }

  /**
   * GET /api/health
   *
   * Lightweight ping — no DB call, no delay.
   * Use in JMeter as a warmup request or in a teardown assertion.
   * (Spring Actuator also provides /actuator/health with more detail.)
   */
  @GetMapping("/health")
  public ResponseEntity<Map<String, String>> health() {
    return ResponseEntity.ok(Map.of(
        "status", "UP",
        "service", "benchmark-api"
    ));
  }
}