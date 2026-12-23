package com.githubsteward.github;

public record GitHubChangedFile(String path, String status, int additions, int deletions) {
}
