package com.githubsteward.analysis;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.agent.Report;
import com.githubsteward.analysis.AnalysisFacts.BaselineStatus;
import com.githubsteward.analysis.AnalysisRun.Status;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import org.springframework.data.domain.PageRequest;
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
        return list(repositoryId, null, 25);
    }

    public List<RunSummary> list(long repositoryId, Long before, int limit) {
        repositories.require(repositoryId);
        if (limit < 1 || limit > 100 || (before != null && before < 1)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "每页应为 1 至 100 条，游标应为有效报告编号");
        }
        return store.summaries(repositoryId, before, PageRequest.of(0, limit));
    }

    public RunDetail get(long id) {
        return detail(store.findById(id).orElseThrow(AnalysisHistoryService::missing));
    }

    public Optional<RunDetail> reusable(long repositoryId, AnalysisFacts facts, String targetTag, String modelConfig) {
        repositories.require(repositoryId);
        if (modelConfig == null || facts.headSha() == null) return Optional.empty();
        return store.reusable(repositoryId, facts.baseTag(), facts.baseSha(), facts.headSha(),
                        facts.defaultBranch(), targetTag, modelConfig, PageRequest.of(0, 1))
                .stream().findFirst()
                .map(this::detail)
                .filter(detail -> detail.report() != null
                        && Objects.equals(detail.baseTag(), facts.baseTag())
                        && Objects.equals(detail.defaultBranch(), facts.defaultBranch())
                        && Objects.equals(detail.report().targetTag(), targetTag)
                        && modelConfig.equals(detail.report().modelConfig()));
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
                errorCode, errorMessage, report == null ? null : report.targetTag(),
                report == null ? null : report.modelConfig())));
    }

    private RunDetail detail(AnalysisRun run) {
        repositories.require(run.getRepositoryId());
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
