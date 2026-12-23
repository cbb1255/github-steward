package com.githubsteward.analysis;

import com.githubsteward.github.GitHubComparison;
import com.githubsteward.github.GitHubRelease;

public record AnalysisFacts(String defaultBranch, BaselineStatus baselineStatus, GitHubRelease baseline,
                            String baseSha, String headSha, GitHubComparison comparison) {
    public String baseTag() {
        return baseline == null ? null : baseline.tagName();
    }

    public CompareCoverage coverage() {
        return comparison == null ? null : CompareCoverage.assess(comparison);
    }

    public enum BaselineStatus {
        UNKNOWN, SELECTED, ABSENT
    }
}
