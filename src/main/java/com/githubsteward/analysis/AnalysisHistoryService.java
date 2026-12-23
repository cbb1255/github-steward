package com.githubsteward.analysis;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.agent.Report;
import com.githubsteward.analysis.AnalysisFacts.BaselineStatus;
import com.githubsteward.analysis.AnalysisRun.Status;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AnalysisHistoryService {
    private final AnalysisRunStore store;
    private final RepositoryService repositories;
    private final ObjectMapper mapper;

    public AnalysisHistoryService(AnalysisRunStore store, RepositoryService repositories, ObjectMapper mapper) {
        this.store = store;
        this.repositories = repositories;
        this.mapper = mapper;
    }

    public List<RunSummary> list(long repositoryId) {
        repositories.require(repositoryId);
        return store.findAllByRepositoryIdOrderByCreatedAtDescIdDesc(repositoryId).stream()
                .map(run -> new RunSummary(run.getId(), repositoryId, run.getCreatedAt(), run.getStatus(),
                        run.getBaselineStatus(), run.getBaseTag(), run.getBaseSha(), run.getHeadSha(),
                        run.getCompareStatus(), run.getErrorCode()))
                .toList();
    }

    public RunDetail get(long id) {
        return detail(store.findById(id).orElseThrow(AnalysisHistoryService::missing));
    }

    public RunDetail lockForTodo(long id) {
        return detail(store.lock(id).orElseThrow(AnalysisHistoryService::missing));
    }

    RunDetail save(long repositoryId, AnalysisFacts facts, Status status, Report report,
                   String errorCode, String errorMessage) {
        var comparison = facts.comparison();
        var snapshot = comparison == null ? null : new StoredFacts(facts.coverage(), comparison.aheadBy(),
                comparison.behindBy(), comparison.commits(), comparison.files());
        return detail(store.save(new AnalysisRun(repositoryId, facts, status, encode(snapshot), encode(report),
                errorCode, errorMessage)));
    }

    private RunDetail detail(AnalysisRun run) {
        var facts = decode(run.getFactsJson(), StoredFacts.class);
        return new RunDetail(run.getId(), run.getRepositoryId(), run.getCreatedAt(), run.getStatus(),
                run.getBaselineStatus(), run.getBaseTag(), run.getBaseSha(), run.getHeadSha(),
                run.getDefaultBranch(), run.getCompareStatus(), facts == null ? null : facts.coverageStatus(),
                decode(run.getReportJson(), Report.class), run.getErrorCode(), run.getErrorMessage());
    }

    private String encode(Object value) {
        try {
            return value == null ? null : mapper.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("报告无法序列化", error);
        }
    }

    private <T> T decode(String json, Class<T> type) {
        try {
            return json == null ? null : mapper.readValue(json, type);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("无法读取已存档的报告", error);
        }
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "ANALYSIS_NOT_FOUND", "报告不存在");
    }

    record StoredFacts(CompareCoverage coverageStatus, int aheadBy, int behindBy,
                       List<com.githubsteward.github.GitHubCommit> commits,
                       List<com.githubsteward.github.GitHubChangedFile> files) {
    }

    public record RunSummary(long id, long repositoryId, Instant createdAt, Status status,
                             BaselineStatus baselineStatus, String baseTag, String baseSha, String headSha,
                             String compareStatus, String errorCode) {
    }

    public record RunDetail(long id, long repositoryId, Instant createdAt, Status status,
                            BaselineStatus baselineStatus, String baseTag, String baseSha, String headSha,
                            String defaultBranch, String compareStatus, CompareCoverage coverageStatus, Report report,
                            String errorCode, String errorMessage) {
    }
}
