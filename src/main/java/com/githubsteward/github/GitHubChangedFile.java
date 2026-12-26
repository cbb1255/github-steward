package com.githubsteward.github;

public record GitHubChangedFile(String path, String status, int additions, int deletions,
                                String patch, boolean patchTruncated) {
    public GitHubChangedFile(String path, String status, int additions, int deletions) {
        this(path, status, additions, deletions, null, false);
    }
}
