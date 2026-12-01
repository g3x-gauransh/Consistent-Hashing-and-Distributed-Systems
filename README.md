# Consistent Hashing and Distributed Systems

A Java project demonstrating consistent hashing with virtual nodes and a Spring Boot REST API for JMeter load-testing practice.

## What is included

- Consistent hash ring using `SHA-256`, sorted ring positions, and virtual nodes.
- Node add/remove demonstrations with key remapping estimates.
- Lookup tracing, replica lookup, distribution analysis, and unit tests.
- A benchmark REST API backed by an in-memory H2 database.
- A JMeter test plan (`View Results in Table.jmx`) for load testing.

## Requirements

- Java 17+
- Maven
- JMeter (optional, for running the included test plan)

## Run the benchmark API

```bash
mvn spring-boot:run
```

The API starts at `http://localhost:8080`. It seeds 50 users on startup.

| Endpoint | Description |
|---|---|
| `GET /api/health` | Basic health check |
| `GET /api/users` | List users |
| `GET /api/users/{id}` | Get a user |
| `POST /api/users` | Create a user |
| `PUT /api/users/{id}` | Update a user |
| `DELETE /api/users/{id}` | Delete a user |
| `GET /api/users/count` | Get the user count |
| `DELETE /api/users/reset` | Delete all users |

The H2 console is available at `http://localhost:8080/h2-console` using:

```text
JDBC URL: jdbc:h2:mem:benchmarkdb
Username: sa
Password: (empty)
```

## Explore consistent hashing

Compile and run one of the demonstration classes:

```bash
mvn compile

# Core ring, distribution, and remapping demo
java -cp target/classes org.example.ConsistentHashRing

# Lookup, wrap-around, and replica routing demo
java -cp target/classes org.example.GetNodeLookup

# Add/remove node walkthrough
java -cp target/classes org.example.NodeManagement
```

Run the ring tests with:

```bash
mvn test
```
