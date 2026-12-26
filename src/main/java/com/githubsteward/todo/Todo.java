package com.githubsteward.todo;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "todos")
public class Todo {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private long runId;
    private String suggestionId;
    private String text;
    private Instant createdAt;
    private String status = "OPEN";
    private Long issueNumber;
    private String issueState;

    protected Todo() {
    }

    Todo(long runId, String suggestionId, String text) {
        this.runId = runId;
        this.suggestionId = suggestionId;
        this.text = text;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getSuggestionId() { return suggestionId; }
    public String getText() { return text; }
    public Instant getCreatedAt() { return createdAt; }
    public String getStatus() { return status; }
    public Long getIssueNumber() { return issueNumber; }
    public String getIssueState() { return issueState; }

    void setStatus(String status) { this.status = status; }

    void track(Long number, String state) {
        this.issueNumber = number;
        this.issueState = state;
    }
}
