package com.githubsteward.repository;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "repositories")
public class RegisteredRepository {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private long githubRepoId;
    private long ownerId;
    private String fullName;
    private String defaultBranch;
    private Instant createdAt;

    protected RegisteredRepository() {
    }

    long ownerId() { return ownerId; }
    public Long getId() { return id; }
    public long getGithubRepoId() { return githubRepoId; }
    public String getFullName() { return fullName; }
    public String getDefaultBranch() { return defaultBranch; }
    public Instant getCreatedAt() { return createdAt; }
}
