package com.githubsteward.analysis;

import com.githubsteward.analysis.AnalysisFacts.BaselineStatus;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubComparison;
import com.githubsteward.github.GitHubRelease;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.github.RepositoryInputParser;
import com.githubsteward.repository.RegisteredRepository;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AnalysisFactsService {
    private final GitHubClient client;
    private final RepositoryService repositories;
    private final ReleaseService releases;
    private final ComparisonPlanner planner;

    public AnalysisFactsService(GitHubClient client, RepositoryService repositories,
                                ReleaseService releases, ComparisonPlanner planner) {
        this.client = client;
        this.repositories = repositories;
        this.releases = releases;
        this.planner = planner;
    }

    CollectedFacts collectFacts(RegisteredRepository repository, String baselineTag, String targetTag,
                                Progress progress) {
        var metadata = repositories.verify(repository);
        var coordinates = RepositoryInputParser.parse(metadata.fullName());
        progress.setBranch(metadata.defaultBranch());
        var published = releases.published(coordinates);
        var baseline = releases.selectBaseline(published, baselineTag);
        if (targetTag != null && published.stream().noneMatch(item -> item.tagName().equals(targetTag))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "TARGET_NOT_RELEASED", "指定目标不在可选发布中");
        }
        progress.select(baseline.orElse(null));
        planner.pinRefs(coordinates, targetTag, progress);
        var pinned = progress.snapshot();
        if (pinned.baseline() != null) {
            progress.compare(client.compareCommits(coordinates, pinned.baseSha(), pinned.headSha()));
        }
        return new CollectedFacts(coordinates, progress.snapshot());
    }

    record CollectedFacts(RepositoryCoordinates coordinates, AnalysisFacts facts) {
    }

    static final class Progress {
        private volatile AnalysisFacts facts;

        Progress(String defaultBranch) {
            facts = new AnalysisFacts(defaultBranch, BaselineStatus.UNKNOWN, null, null, null, null);
        }

        AnalysisFacts snapshot() {
            return facts;
        }

        void setBranch(String branch) {
            facts = new AnalysisFacts(branch, BaselineStatus.UNKNOWN, null, null, null, null);
        }

        void select(GitHubRelease release) {
            var status = release == null ? BaselineStatus.ABSENT : BaselineStatus.SELECTED;
            facts = new AnalysisFacts(facts.defaultBranch(), status, release, null, null, null);
        }

        void pinBase(String sha) {
            facts = new AnalysisFacts(facts.defaultBranch(), facts.baselineStatus(), facts.baseline(), sha, null, null);
        }

        void pinHead(String sha) {
            facts = new AnalysisFacts(facts.defaultBranch(), facts.baselineStatus(), facts.baseline(),
                    facts.baseSha(), sha, null);
        }

        void compare(GitHubComparison comparison) {
            facts = new AnalysisFacts(facts.defaultBranch(), facts.baselineStatus(), facts.baseline(),
                    facts.baseSha(), facts.headSha(), comparison);
        }
    }
}
