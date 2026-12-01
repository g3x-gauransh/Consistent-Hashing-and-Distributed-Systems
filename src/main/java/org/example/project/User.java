package org.example.project;

import jakarta.persistence.*;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;

/**
 * Simple User entity stored in H2.
 * Kept intentionally minimal — enough to exercise real DB reads/writes
 * without distraction from the benchmarking focus.
 */
@Entity
@Table(name = "users")
public class User {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @NotBlank(message = "Name is required")
  @Column(nullable = false)
  private String name;

  @Email(message = "Must be a valid email")
  @NotBlank(message = "Email is required")
  @Column(nullable = false, unique = true)
  private String email;

  @Column(nullable = false, updatable = false)
  private Instant createdAt = Instant.now();

  // ── Constructors ─────────────────────────────────────────────────────────

  public User() {}

  public User(String name, String email) {
    this.name  = name;
    this.email = email;
  }

  // ── Getters / Setters ────────────────────────────────────────────────────

  public Long    getId()        { return id; }
  public String  getName()      { return name; }
  public String  getEmail()     { return email; }
  public Instant getCreatedAt() { return createdAt; }

  public void setId(Long id)          { this.id = id; }
  public void setName(String name)    { this.name = name; }
  public void setEmail(String email)  { this.email = email; }
}