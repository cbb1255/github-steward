package com.githubsteward.analysis;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.githubsteward.agent.EvidenceRegistry;
import com.githubsteward.agent.ReportAgent;
import com.githubsteward.agent.ReportOutputValidator;
import com.githubsteward.agent.ReportOutputValidator.ValidatedContent;
import com.githubsteward.agent.ReportTools;
import com.githubsteward.analysis.AnalysisHistoryService.RunDetail;
import com.githubsteward.analysis.AnalysisRun.Status;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubException;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ReleaseAnalysisService {
    private final RepositoryService repositories;
    private final AnalysisFactsService collector;
    private final GitHubClient github;
    private final AnalysisHistoryService history;
    private final ReportAgent agent;
    private final ReportOutputValidator validator;
    private final Duration timeout;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ReleaseAnalysisService(RepositoryService repositories, AnalysisFactsService collector, GitHubClient github,
                                  AnalysisHistoryService history, ReportAgent agent, ReportOutputValidator validator,
                                  @Value("${steward.analysis-timeout}") Duration timeout) {
        this.repositories = repositories;
        this.collector = collector;
        this.github = github;
        this.history = history;
        this.agent = agent;
        this.validator = validator;
        this.timeout = timeout;
    }

    public RequestedRun generateReport(long repositoryId, String baselineTag) {
        return generateReport(repositoryId, baselineTag, null);
    }

    public RequestedRun generateReport(long repositoryId, String baselineTag, String targetTag) {
        return generateReport(repositoryId, baselineTag, targetTag, false);
    }

    public RequestedRun generateReport(long repositoryId, String baselineTag, String targetTag, boolean reuse) {
        var repository = repositories.require(repositoryId);
        var progress = new AnalysisFactsService.Progress(repository.getDefaultBranch());
        long deadline = System.nanoTime() + timeout.toNanos();
        AnalysisFactsService.CollectedFacts collected;
        try {
            collected = before(deadline, () -> collector.collectFacts(repository, baselineTag, targetTag, progress));
        } catch (GitHubException error) {
            return fail(repositoryId, progress.snapshot(), error.code(), error.getMessage(),
                    error.httpStatus(), error.retryAfterSeconds());
        } catch (ApiException error) {
            return fail(repositoryId, progress.snapshot(), error.code(), error.getMessage(), error.status().value(), null);
        } catch (AnalysisTimeout error) {
            return fail(repositoryId, progress.snapshot(), "ANALYSIS_TIMEOUT", "获取发布事实超过时限", 504, null);
        }

        var facts = collected.facts();
        String modelConfig = agent.configuration();
        if (reuse && (facts.comparison() == null || facts.comparison().interruptedReason() == null)) {
            var previous = history.reusable(repositoryId, facts, targetTag, modelConfig);
            if (previous.isPresent()) return new RequestedRun(previous.get(), 200, null, true);
        }
        var evidence = new EvidenceRegistry();
        try {
            AnalysisReports.registerFacts(collected.coordinates(), facts, evidence);
        } catch (IllegalArgumentException error) {
            return fail(repositoryId, facts, "GITHUB_INVALID_EVIDENCE", "GitHub 证据来源不符合约定", 502, null);
        }

        var tools = new ReportTools(github, collected.coordinates(), facts, evidence);
        ModelResult modelResult;
        if (AnalysisReports.identical(facts)) {
            modelResult = new ModelResult(new ValidatedContent(java.util.List.of(), java.util.List.of(),
                    java.util.List.of()), null, null);
        } else if (facts.comparison() != null && facts.comparison().interruptedReason() != null) {
            modelResult = new ModelResult(null, "GITHUB_RATE_LIMITED", facts.comparison().interruptedReason());
        } else {
            try {
                before(deadline, () -> {
                    tools.captureActions();
                    return null;
                });
                modelResult = generateContent(deadline, facts, evidence, tools);
            } catch (AnalysisTimeout error) {
                modelResult = new ModelResult(null, "ANALYSIS_TIMEOUT", "读取工作流超时，已保留事实摘要");
            }
        }
        var report = AnalysisReports.compose(facts, evidence, tools, modelResult.content(), targetTag, modelConfig);
        Status status = modelResult.content() == null
                ? Status.FACTS_ONLY
                : facts.baseline() == null ? Status.NO_BASELINE : Status.COMPLETED;
        var detail = history.save(repositoryId, facts, status, report, modelResult.code(), modelResult.message());
        return new RequestedRun(detail, 200, null);
    }

    private ModelResult generateContent(long deadline, AnalysisFacts facts, EvidenceRegistry evidence, ReportTools tools) {
        if (!agent.available()) {
            return new ModelResult(null, "MODEL_NOT_CONFIGURED", "模型未配置，已保留事实摘要");
        }
        try {
            return before(deadline, () -> {
                String feedback = null;
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        if (attempt > 0) tools.retry();
                        var content = validator.validate(agent.generate(facts, evidence, tools, feedback), evidence, facts);
                        return new ModelResult(content, null, null);
                    } catch (ReportOutputValidator.InvalidOutput error) {
                        feedback = error.getMessage();
                    }
                }
                return new ModelResult(null, "MODEL_OUTPUT_INVALID",
                        "模型报告校验失败，已保留事实摘要。" + feedback + "。");
            });
        } catch (ReportAgent.Failure error) {
            return new ModelResult(null, error.code(), error.getMessage() + "，已保留事实摘要");
        } catch (AnalysisTimeout error) {
            return new ModelResult(null, "ANALYSIS_TIMEOUT", "模型分析超过时限，已保留事实摘要");
        }
    }

    private RequestedRun fail(long repositoryId, AnalysisFacts facts, String code, String message,
                              int status, Integer retryAfterSeconds) {
        return new RequestedRun(history.save(repositoryId, facts, Status.FAILED, null, code, message),
                status, retryAfterSeconds);
    }

    private <T> T before(long deadline, Callable<T> action) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new AnalysisTimeout();
        }
        var task = executor.submit(action);
        try {
            return task.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException error) {
            task.cancel(true);
            throw new AnalysisTimeout();
        } catch (InterruptedException error) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new AnalysisTimeout();
        } catch (ExecutionException error) {
            if (error.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            if (error.getCause() instanceof Error cause) {
                throw cause;
            }
            throw new IllegalStateException("分析任务执行失败", error.getCause());
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }

    public record RequestedRun(RunDetail detail, int httpStatus, Integer retryAfterSeconds, boolean reused) {
        public RequestedRun(RunDetail detail, int httpStatus, Integer retryAfterSeconds) {
            this(detail, httpStatus, retryAfterSeconds, false);
        }
    }

    private record ModelResult(ValidatedContent content, String code, String message) {
    }

    private static final class AnalysisTimeout extends RuntimeException {
    }
}
