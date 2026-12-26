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

    void pinRefs(RepositoryCoordinates coordinates, String targetTag, AnalysisFactsService.Progress progress) {
        var facts = progress.snapshot();
        if (facts.baseline() != null) {
            String baseSha = client.resolveCommit(coordinates, "refs/tags/" + facts.baseTag());
            progress.pinBase(baseSha);
        }
        String headRef = targetTag == null ? "refs/heads/" + facts.defaultBranch() : "refs/tags/" + targetTag;
        String headSha = targetTag != null && targetTag.equals(facts.baseTag())
                ? progress.snapshot().baseSha() : client.resolveCommit(coordinates, headRef);
        progress.pinHead(headSha);
    }
}
