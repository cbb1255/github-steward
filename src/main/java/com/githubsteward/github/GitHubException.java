package com.githubsteward.github;

public final class GitHubException extends RuntimeException {
    private final String code;
    private final int status;
    private final Integer retryAfterSeconds;

    public GitHubException(String code, int status, String message) {
        this(code, status, message, null);
    }

    public GitHubException(String code, int status, String message, Integer retryAfterSeconds) {
        super(message);
        this.code = code;
        this.status = status;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public String code() { return code; }
    public int httpStatus() { return status; }
    public Integer retryAfterSeconds() { return retryAfterSeconds; }
}
