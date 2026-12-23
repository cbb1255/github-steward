package com.githubsteward.analysis;

import com.githubsteward.github.GitHubComparison;

public record CompareCoverage(Coverage commits, Coverage files, int returnedCommits,
                              int totalCommits, Integer returnedFiles) {
    public static CompareCoverage assess(GitHubComparison comparison) {
        int commitsRead = comparison.commits().size();
        boolean commitsComplete = comparison.commitsComplete() && commitsRead >= comparison.totalCommits();
        Integer filesRead = comparison.files() == null ? null : comparison.files().size();
        Coverage fileCoverage = filesRead == null
                ? Coverage.UNKNOWN
                : filesRead >= 300 ? Coverage.INCOMPLETE : Coverage.COMPLETE;
        return new CompareCoverage(commitsComplete ? Coverage.COMPLETE : Coverage.INCOMPLETE,
                fileCoverage, commitsRead, comparison.totalCommits(), filesRead);
    }

    public enum Coverage {
        COMPLETE, INCOMPLETE, UNKNOWN
    }
}
