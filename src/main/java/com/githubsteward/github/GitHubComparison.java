package com.githubsteward.github;

import java.util.List;

public record GitHubComparison(String status, int aheadBy, int behindBy, int totalCommits,
                               List<GitHubCommit> commits, List<GitHubChangedFile> files,
                               boolean commitsComplete, String url) {
}
