package com.githubsteward.agent;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.githubsteward.agent.Report.ToolTrace;
import com.githubsteward.analysis.AnalysisFacts;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubException;
import com.githubsteward.github.RepositoryCoordinates;

public final class ReportTools {
    private static final int CALL_LIMIT = 4;
    private static final int TEXT_LIMIT = 6_000;
    private final GitHubClient client;
    private final RepositoryCoordinates repository;
    private final AnalysisFacts facts;
    private final EvidenceRegistry evidence;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<ToolTrace> trace = new CopyOnWriteArrayList<>();

    public ReportTools(GitHubClient client, RepositoryCoordinates repository,
                       AnalysisFacts facts, EvidenceRegistry evidence) {
        this.client = client;
        this.repository = repository;
        this.facts = facts;
        this.evidence = evidence;
    }

    public ToolReadResult readReadme() {
        takeCall();
        String ref = facts.headSha();
        try {
            var readme = client.readReadme(repository, ref);
            if (readme.isEmpty() || readme.get().text().isBlank()) {
                return unavailable("readReadme", ref, "MISSING_README");
            }
            var doc = readme.get();
            return record("readReadme", "README", ref, doc.url(), doc.text());
        } catch (GitHubException error) {
            return unavailable("readReadme", ref, error.code());
        }
    }

    public ToolReadResult readReleaseNotes() {
        takeCall();
        if (facts.baseline() == null) {
            return unavailable("readReleaseNotes", null, "NO_BASELINE");
        }
        var release = facts.baseline();
        if (release.body() == null || release.body().isBlank()) {
            return unavailable("readReleaseNotes", release.tagName(), "MISSING_RELEASE_NOTES");
        }
        return record("readReleaseNotes", "RELEASE_NOTES", release.tagName(), release.url(), release.body());
    }

    public List<ToolTrace> trace() {
        return List.copyOf(trace);
    }

    private void takeCall() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ReportAgent.Failure("ANALYSIS_TIMEOUT", "分析超时");
        }
        if (calls.incrementAndGet() > CALL_LIMIT) {
            throw new ReportAgent.Failure("TOOL_LIMIT", "模型补查次数达到上限");
        }
    }

    private ToolReadResult record(String tool, String type, String ref, String url, String text) {
        String bounded = limit(text, TEXT_LIMIT);
        var item = evidence.record(type, url, ref, limit(bounded, 420));
        trace.add(new ToolTrace(tool, ref, "OK", item.id()));
        return new ToolReadResult("OK", item.id(), ref, bounded, text.length() > TEXT_LIMIT);
    }

    private ToolReadResult unavailable(String tool, String ref, String outcome) {
        trace.add(new ToolTrace(tool, ref, outcome, null));
        return new ToolReadResult(outcome, null, ref, null, false);
    }

    private String limit(String text, int length) {
        if (text.length() <= length) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length;
        return text.substring(0, end);
    }

    public record ToolReadResult(String status, String evidenceId, String ref, String text, boolean truncated) {
    }
}
