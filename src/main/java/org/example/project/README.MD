# benchmark-api

Minimal Spring Boot REST API built for JMeter benchmarking practice.

## Stack

- Spring Boot 3.2 (requires Java 17+)
- Spring Data JPA + H2 in-memory database (zero setup)
- Spring Validation + Actuator

---

## Run

```bash
cd benchmarkapi
mvn spring-boot:run
```

Server starts on http://localhost:8080
H2 console:      http://localhost:8080/h2-console  (JDBC URL: jdbc:h2:mem:benchmarkdb)

---

## Endpoints

### Core CRUD

| Method | URL                  | Body                          | Simulated delay | Notes                        |
|--------|----------------------|-------------------------------|-----------------|------------------------------|
| GET    | /api/users           | —                             | 20ms            | Returns all users            |
| GET    | /api/users/{id}      | —                             | 10ms            | 404 if not found             |
| POST   | /api/users           | {"name":"x","email":"x@x.com"}| 50ms            | 409 if email exists          |
| PUT    | /api/users/{id}      | {"name":"x","email":"x@x.com"}| 40ms            | 404 if not found             |
| DELETE | /api/users/{id}      | —                             | 30ms            | 204 on success               |

### JMeter Helpers

| Method | URL                  | Purpose                                             |
|--------|----------------------|-----------------------------------------------------|
| GET    | /api/health          | Warmup / teardown ping — no delay, no DB call       |
| GET    | /api/users/count     | Assert total record count after a test run          |
| DELETE | /api/users/reset     | Wipe all users — use in setUp Thread Group          |
| GET    | /actuator/health     | Spring Actuator health with DB status               |
| GET    | /actuator/metrics    | JVM metrics, thread counts, HTTP request stats      |

---

## Sample curl commands

```bash
# Health check
curl http://localhost:8080/api/health

# List all users (50 seeded on startup)
curl http://localhost:8080/api/users

# Get one user
curl http://localhost:8080/api/users/1

# Create a user
curl -X POST http://localhost:8080/api/users \
  -H "Content-Type: application/json" \
  -d '{"name":"Gauransh","email":"gauransh@benchmark.dev"}'

# Update a user
curl -X PUT http://localhost:8080/api/users/1 \
  -H "Content-Type: application/json" \
  -d '{"name":"Gauransh Kumar","email":"gauransh@benchmark.dev"}'

# Delete a user
curl -X DELETE http://localhost:8080/api/users/1

# Check count
curl http://localhost:8080/api/users/count

# Reset all users (before a fresh benchmark run)
curl -X DELETE http://localhost:8080/api/users/reset
```

---

## JMeter test scenarios

### Scenario 1 — Read-heavy (GET all)
- Thread Group: 50 threads, 5s ramp-up, 100 loops
- HTTP Sampler: GET /api/users
- Expected: ~20ms avg latency, high throughput

### Scenario 2 — Write-heavy (POST users)
- Thread Group: 50 threads, 5s ramp-up, 100 loops
- HTTP Sampler: POST /api/users
- Body: {"name":"User ${__Random(1,99999,)}","email":"user${__threadNum}_${__Random(1,99999,)}@test.com"}
- Expected: ~50ms avg latency, lower throughput than GET

### Scenario 3 — Mixed read/write
- Thread Group 1: 40 threads → GET /api/users
- Thread Group 2: 10 threads → POST /api/users
- Compare p95 between the two groups

### Scenario 4 — Saturation test
- Gradually increase threads: 10 → 50 → 100 → 200
- Watch for the thread count where p99 spikes or error rate climbs
- That inflection point is the saturation point of the API

---

## Tuning knobs (application.properties)

```properties
# Lower this to force saturation faster — great for observing thread exhaustion
server.tomcat.threads.max=200   # try 10, 20, 50

# Increase artificial delays to simulate a slower database
# Edit UserService.sleep() values directly
```