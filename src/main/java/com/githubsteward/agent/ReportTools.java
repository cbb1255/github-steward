package com.githubsteward.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.githubsteward.agent.Report.ModelCall;
import com.githubsteward.agent.Report.ModelUsage;
import com.githubsteward.agent.Report.ToolTrace;
import com.githubsteward.analysis.AnalysisFacts;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubException;
import com.githubsteward.github.RepositoryCoordinates;
import org.springframework.ai.chat.metadata.Usage;

public final class ReportTools {
    static final int COMMIT_SAMPLE = 8;
    static final int FILE_SAMPLE = 15;
    private static final int TEXT_LIMIT = 6_000;
    private final GitHubClient client;
    private final RepositoryCoordinates repository;
    private final AnalysisFacts facts;
    private final EvidenceRegistry evidence;
    private final Map<String, ToolReadResult> cache = new HashMap<>();
    private final List<ToolTrace> trace = new CopyOnWriteArrayList<>();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private int requests;
    private int invocations;
    private int calls;
    private int retries;
    private long durationNanos;
    private long started;
    private final List<ModelCall> rounds = new ArrayList<>();

    public ReportTools(GitHubClient client, RepositoryCoordinates repository,
                       AnalysisFacts facts, EvidenceRegistry evidence) {
        this.client = client;
        this.repository = repository;
        this.facts = facts;
        this.evidence = evidence;
    }

    public ToolReadResult readReadme() {
        return read("readReadme", 0);
    }

    public ToolReadResult readReleaseNotes() {
        return read("readReleaseNotes", 0);
    }

    // One instance per analysis. Indices refer only to rows sent in this run's prompt.
    public ToolReadResult read(String tool, int index) {
        if (Thread.currentThread().isInterrupted()) throw new ReportAgent.Failure("ANALYSIS_TIMEOUT", "分析超时");
        if (++invocations > 16) throw new ReportAgent.Failure("TOOL_LIMIT", "模型工具调用轮数达到上限");
        String key = tool + "/" + index;
        var cached = cache.get(key);
        if (cached != null) {
            trace.add(new ToolTrace(tool, cached.ref(), "CACHED", cached.evidenceId()));
            return cached;
        }
        try {
            var result = fetch(tool, index);
            if (result.evidenceId() != null) cache.put(key, result);
            return result;
        } catch (GitHubException error) {
            warnings.add(error.getMessage());
            return unavailable(tool, facts.headSha(), error.code());
        }
    }

    private ToolReadResult fetch(String tool, int index) {
        String ref = facts.headSha();
        var compare = facts.comparison();
        switch (tool) {
            case "readReadme" -> {
                takeRequest();
                var doc = client.readReadme(repository, ref);
                if (doc.isEmpty() || doc.get().text().isBlank()) return unavailable(tool, ref, "MISSING_README");
                return record(tool, "README", ref, doc.get().url(), doc.get().text(), false);
            }
            case "readReleaseNotes" -> {
                var release = facts.baseline();
                if (release == null) return unavailable(tool, null, "NO_BASELINE");
                if (release.body() == null || release.body().isBlank()) {
                    return unavailable(tool, release.tagName(), "MISSING_RELEASE_NOTES");
                }
                return record(tool, "RELEASE_NOTES", release.tagName(), release.url(), release.body(), false);
            }
            case "readDiff", "readSource" -> {
                if (compare == null || compare.files() == null || index < 0 || index >= FILE_SAMPLE
                        || index >= compare.files().size()) return unavailable(tool, ref, "INVALID_FILE_INDEX");
                var file = compare.files().get(index);
                if (tool.equals("readDiff")) {
                    if (file.patch() == null || file.patch().isBlank()) return unavailable(tool, ref, "NO_PATCH");
                    String version = facts.baseSha() + "..." + ref + " " + file.path();
                    return record(tool, "PATCH", version, compare.url(), file.patch(), file.patchTruncated());
                }
                if ("removed".equals(file.status())) ref = facts.baseSha();
                takeRequest();
                var doc = client.readSource(repository, ref, file.path());
                return record(tool, "SOURCE", ref, doc.url(), doc.text(), false);
            }
            case "readCommit", "readPullRequests" -> {
                if (compare == null || index < 0 || index >= COMMIT_SAMPLE
                        || index >= compare.commits().size()) return unavailable(tool, ref, "INVALID_COMMIT_INDEX");
                var commit = compare.commits().get(index);
                takeRequest();
                if (tool.equals("readCommit")) {
                    var doc = client.readCommit(repository, commit.sha());
                    return record(tool, "COMMIT", commit.sha(), doc.url(), doc.text(), false);
                }
                var pulls = client.readPullRequests(repository, commit.sha());
                if (pulls.isEmpty()) return unavailable(tool, commit.sha(), "NO_PULL_REQUEST");
                var summaries = new ArrayList<String>();
                for (var pr : pulls) {
                    var item = record(tool, "PULL_REQUEST", commit.sha(), pr.url(), pr.text(), false);
                    summaries.add(item.evidenceId() + " " + item.text());
                }
                String joined = String.join("\n", summaries);
                return new ToolReadResult("OK", trace.getLast().evidenceId(), commit.sha(), limit(joined),
                        joined.length() > TEXT_LIMIT || pulls.stream().anyMatch(pr -> pr.text().length() > TEXT_LIMIT));
            }
            case "readIssue" -> {
                if (index < 1 || compare == null) return unavailable(tool, ref, "UNRELATED_ISSUE");
                var match = Pattern.compile("(?<![\\w/])#" + index + "(?!\\d)").asPredicate();
                boolean linked = compare.commits().stream().limit(COMMIT_SAMPLE).anyMatch(c -> match.test(c.message()))
                        || evidence.snapshot().stream().filter(e -> e.type().equals("PULL_REQUEST"))
                        .anyMatch(e -> match.test(e.summary()));
                if (!linked) return unavailable(tool, ref, "UNRELATED_ISSUE");
                takeRequest();
                var issue = client.readIssue(repository, index);
                return record(tool, "ISSUE", ref, issue.url(), issue.text(), false);
            }
            default -> throw new ReportAgent.Failure("MODEL_TOOL_UNKNOWN", "模型请求了未注册的工具");
        }
    }

    public void captureActions() {
        try {
            var runs = client.readActions(repository, facts.headSha());
            if (runs.isEmpty()) {
                warnings.add("未查到目标提交的 GitHub Actions 运行记录，请核对测试情况。");
                return;
            }
            boolean needsReview = false;
            for (var run : runs) {
                String result = run.conclusion() == null ? run.status() : run.conclusion();
                var item = evidence.record("ACTIONS", run.url(), facts.headSha(), run.name() + " " + result);
                trace.add(new ToolTrace("readActions", facts.headSha(), "OK", item.id()));
                if (!"completed".equals(run.status()) || !"success".equals(run.conclusion())) needsReview = true;
            }
            warnings.add(needsReview ? "目标提交最近十次内存在未成功或未完成的工作流，请检查 Actions。"
                    : "已读取的目标工作流已成功，仍需确认实际运行了哪些测试。");
        } catch (GitHubException error) {
            warnings.add("无法核对 Actions。" + error.getMessage());
        }
    }

    public List<String> warnings() { return List.copyOf(warnings); }
    public List<ToolTrace> trace() { return List.copyOf(trace); }

    public synchronized void retry() { retries++; }

    synchronized void startCall() {
        if (calls >= 6) throw new ReportAgent.Failure("MODEL_LIMIT", "模型交互总轮数达到上限");
        calls++;
        started = System.nanoTime();
    }

    synchronized void finishCall(Usage usage) {
        long duration = System.nanoTime() - started;
        durationNanos += duration;
        started = 0;
        boolean reported = usage != null && usage.getNativeUsage() != null;
        rounds.add(new ModelCall(retries + 1, TimeUnit.NANOSECONDS.toMillis(duration),
                reported ? usage.getPromptTokens() : null, reported ? usage.getCompletionTokens() : null));
    }

    public synchronized ModelUsage usage() {
        long elapsed = durationNanos + (started == 0 ? 0 : System.nanoTime() - started);
        var snapshot = new ArrayList<>(rounds);
        if (started != 0) {
            snapshot.add(new ModelCall(retries + 1, TimeUnit.NANOSECONDS.toMillis(elapsed - durationNanos), null, null));
        }
        boolean complete = !snapshot.isEmpty() && snapshot.stream()
                .allMatch(item -> item.inputTokens() != null && item.outputTokens() != null);
        return new ModelUsage(calls, retries, TimeUnit.NANOSECONDS.toMillis(elapsed),
                complete ? snapshot.stream().mapToLong(ModelCall::inputTokens).sum() : null,
                complete ? snapshot.stream().mapToLong(ModelCall::outputTokens).sum() : null,
                List.copyOf(snapshot));
    }

    public int modelCommits() {
        return calls > 0 && facts.comparison() != null ? Math.min(COMMIT_SAMPLE, facts.comparison().commits().size()) : 0;
    }

    public Integer modelFiles() {
        if (facts.comparison() == null || facts.comparison().files() == null) return null;
        return calls > 0 ? Math.min(FILE_SAMPLE, facts.comparison().files().size()) : 0;
    }

    private void takeRequest() {
        if (++requests > 4) throw new ReportAgent.Failure("TOOL_LIMIT", "GitHub 补查次数达到上限");
    }

    private ToolReadResult record(String tool, String type, String ref, String url, String text, boolean truncated) {
        var item = evidence.record(type, url, ref, limit(text), truncated || text.length() > TEXT_LIMIT);
        trace.add(new ToolTrace(tool, ref, "OK", item.id()));
        return new ToolReadResult("OK", item.id(), ref, item.summary(), item.truncated());
    }

    private ToolReadResult unavailable(String tool, String ref, String outcome) {
        trace.add(new ToolTrace(tool, ref, outcome, null));
        return new ToolReadResult(outcome, null, ref, null, false);
    }

    private String limit(String text) {
        if (text.length() <= TEXT_LIMIT) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(TEXT_LIMIT - 1)) ? TEXT_LIMIT - 1 : TEXT_LIMIT);
    }

    public record ToolReadResult(String status, String evidenceId, String ref, String text, boolean truncated) {
    }
}
