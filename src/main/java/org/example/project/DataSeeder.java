package org.example.project;

import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

/**
 * Seeds 50 users into H2 on startup.
 *
 * Why seed data?
 *   GET /api/users and GET /api/users/{id} need existing records to be
 *   meaningful benchmarks. Without seed data, GET all returns an empty
 *   list in <1ms — not a useful load test target.
 *
 *   50 users is enough to make GET all do real work without slowing startup.
 *
 * Reset:
 *   Call DELETE /api/users/reset from JMeter's setUp Thread Group if you
 *   want a clean slate before a POST-heavy benchmark run.
 */
@Component
public class DataSeeder implements CommandLineRunner {

  private final UserRepository repo;

  public DataSeeder(UserRepository repo) {
    this.repo = repo;
  }

  @Override
  public void run(String... args) {
    if (repo.count() > 0) return;   // don't reseed if data already exists

    for (int i = 1; i <= 50; i++) {
      repo.save(new User(
          "User " + i,
          "user" + i + "@benchmark.dev"
      ));
    }

    System.out.println("[DataSeeder] Seeded 50 users into H2.");
    System.out.println("[DataSeeder] H2 console: http://localhost:8080/h2-console");
    System.out.println("[DataSeeder] JDBC URL:    jdbc:h2:mem:benchmarkdb");
  }
}