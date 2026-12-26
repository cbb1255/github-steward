package com.githubsteward.github;

import java.util.List;

public record GitHubComparison(String status, int aheadBy, int behindBy, int totalCommits,
                               List<GitHubCommit> commits, List<GitHubChangedFile> files,
                               boolean commitsComplete, String url, String interruptedReason) {
    public GitHubComparison(String status, int aheadBy, int behindBy, int totalCommits,
                            List<GitHubCommit> commits, List<GitHubChangedFile> files,
                            boolean commitsComplete, String url) {
        this(status, aheadBy, behindBy, totalCommits, commits, files, commitsComplete, url, null);
    }
}
