package org.example.project;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Service layer with intentional artificial delays.
 *
 * WHY artificial delays?
 *   Without them, H2 responds in <1ms and JMeter will just measure
 *   network + thread overhead — not useful for benchmarking practice.
 *   These delays simulate:
 *     GET all    → 20ms  (light DB read, some processing)
 *     GET by id  → 10ms  (indexed lookup)
 *     POST       → 50ms  (write + validation, like a real DB insert)
 *     DELETE     → 30ms  (DB delete + cascade)
 *
 * During JMeter experiments, try:
 *   - Commenting out delays entirely → see baseline throughput
 *   - Increasing POST delay to 200ms → see how slow writes affect p99
 */
@Service
public class UserService {

  private final UserRepository repo;

  public UserService(UserRepository repo) {
    this.repo = repo;
  }

  // ── Read all ──────────────────────────────────────────────────────────────

  public List<User> getAllUsers() {
    sleep(20);                          // simulate light read latency
    return repo.findAll();
  }

  // ── Read one ──────────────────────────────────────────────────────────────

  public User getUserById(Long id) {
    sleep(10);                          // indexed lookup, fast
    return repo.findById(id)
        .orElseThrow(() -> new ResponseStatusException(
            HttpStatus.NOT_FOUND, "User not found: " + id));
  }

  // ── Create ────────────────────────────────────────────────────────────────

  public User createUser(User user) {
    sleep(50);                          // simulate DB write latency

    if (repo.existsByEmail(user.getEmail())) {
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "Email already exists: " + user.getEmail());
    }
    return repo.save(user);
  }

  // ── Update ────────────────────────────────────────────────────────────────

  public User updateUser(Long id, User updated) {
    sleep(40);

    User existing = getUserById(id);
    existing.setName(updated.getName());
    existing.setEmail(updated.getEmail());
    return repo.save(existing);
  }

  // ── Delete ────────────────────────────────────────────────────────────────

  public void deleteUser(Long id) {
    sleep(30);

    if (!repo.existsById(id)) {
      throw new ResponseStatusException(
          HttpStatus.NOT_FOUND, "User not found: " + id);
    }
    repo.deleteById(id);
  }

  // ── Helper ────────────────────────────────────────────────────────────────

  private void sleep(long ms) {
    try { Thread.sleep(ms); }
    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }
}