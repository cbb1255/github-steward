package com.githubsteward.analysis;

import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.RepositoryCoordinates;
import org.springframework.stereotype.Component;

@Component
public class ComparisonPlanner {
    private final GitHubClient client;

    public ComparisonPlanner(GitHubClient client) {
        this.client = client;
    }

    void pinRefs(RepositoryCoordinates coordinates, AnalysisFactsService.Progress progress) {
        var facts = progress.snapshot();
        if (facts.baseline() != null) {
            String baseSha = client.resolveCommit(coordinates, "refs/tags/" + facts.baseTag());
            progress.pinBase(baseSha);
        }
        String headSha = client.resolveCommit(coordinates, "refs/heads/" + facts.defaultBranch());
        progress.pinHead(headSha);
    }
}
