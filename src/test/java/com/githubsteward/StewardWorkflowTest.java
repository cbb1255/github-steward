package com.githubsteward;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.agent.ReportAgent;
import com.githubsteward.agent.ReportTools;
import com.githubsteward.analysis.AnalysisRunStore;
import com.githubsteward.github.GitHubChangedFile;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubCommit;
import com.githubsteward.github.GitHubComparison;
import com.githubsteward.github.GitHubException;
import com.githubsteward.github.GitHubRelease;
import com.githubsteward.github.GitHubRepository;
import com.githubsteward.github.ReadmeDocument;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.repository.RepositoryStore;
import com.githubsteward.todo.TodoStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "steward.analysis-timeout=2s")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StewardWorkflowTest {
    private static final RepositoryCoordinates PROJECT = new RepositoryCoordinates("test", "project");
    private static final RepositoryCoordinates OTHER = new RepositoryCoordinates("test", "other");
    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);
    private static final String NEXT = "c".repeat(40);
    private static final String URL = "https://github.com/test/project";
    private static final String EMPTY_MODEL_REPORT = """
            {"confirmedChanges":[],"unknowns":[],"suggestions":[]}
            """;
    private static final GitHubRelease STABLE = new GitHubRelease("v1", false, false,
            Instant.parse("2025-07-01T13:30:00Z"), URL + "/releases/tag/v1", "正式版说明未列出小组件");
    private static final GitHubRelease BETA = new GitHubRelease("v2-beta", false, true,
            Instant.parse("2025-08-01T13:30:00Z"), URL + "/releases/tag/v2-beta", "旧版 beta 未包含小组件");
    private static final GitHubRelease DRAFT = new GitHubRelease("v3", true, false,
            Instant.parse("2025-09-01T13:30:00Z"), URL + "/releases/tag/v3", null);

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired TodoStore todos;
    @Autowired AnalysisRunStore runs;
    @Autowired RepositoryStore repositories;
    @MockitoBean GitHubClient github;
    @MockitoBean ReportAgent agent;

    @BeforeEach
    void fixtures() {
        todos.deleteAll();
        runs.deleteAll();
        repositories.deleteAll();
        when(github.getRepository(PROJECT)).thenReturn(new GitHubRepository(41, "test/project", "master"));
        when(github.getRepository(OTHER)).thenReturn(new GitHubRepository(42, "test/other", "main"));
        when(github.listReleases(PROJECT)).thenReturn(List.of(STABLE, DRAFT, BETA));
        when(github.resolveCommit(PROJECT, "refs/tags/v1")).thenReturn(BASE);
        when(github.resolveCommit(PROJECT, "refs/tags/v2-beta")).thenReturn(BASE);
        when(github.resolveCommit(PROJECT, "refs/heads/master")).thenReturn(HEAD);
        when(github.compareCommits(PROJECT, BASE, HEAD)).thenReturn(comparison("ahead", true, List.of()));
    }

    @Test
    void healthAndPageAreAvailable() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"));
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(result -> assertThat(new String(
                        result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)).contains("发布检查"));
    }

    @Test
    void registersOnceAndRejectsMalformedAndUnavailableInput() throws Exception {
        register("{\"input\":\"https://example.com/test/project\"}").andExpect(status().isBadRequest());
        verifyNoInteractions(github);
        long id = registerProject();
        register("{\"input\":\"https://github.com/test/project.git/\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.defaultBranch").value("master"));
        when(github.getRepository(OTHER)).thenThrow(new GitHubException("REPOSITORY_UNAVAILABLE", 404, "仓库不可用"));
        register("{\"input\":\"test/other\"}").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPOSITORY_UNAVAILABLE"));
        assertThat(repositories.count()).isOne();
    }

    @Test
    void listsValidReleasesAndRejectsAnUnlistedExplicitBaseline() throws Exception {
        long id = registerProject();
        mvc.perform(get("/api/repositories/{id}/releases", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.releases.length()").value(2))
                .andExpect(jsonPath("$.releases[0].prerelease").value(true))
                .andExpect(jsonPath("$.defaultTag").value("v2-beta"));
        analyze(id, "{}").andExpect(jsonPath("$.baseTag").value("v2-beta"));
        analyze(id, "{\"baselineTag\":\"v1\"}").andExpect(jsonPath("$.baseTag").value("v1"));
        analyze(id, "{\"baselineTag\":\"v3\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BASELINE_NOT_RELEASED"));
        analyze(id, "{\"baselineTag\":\"does-not-exist\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BASELINE_NOT_RELEASED"));
        verify(github, times(2)).compareCommits(PROJECT, BASE, HEAD);
    }

    @Test
    void reportPinsTheComparedShaAndKeepsOldHistory() throws Exception {
        enableEmptyAgent();
        long id = registerProject();
        long first = resultId(analyze(id, "{}").andExpect(jsonPath("$.headSha").value(HEAD)));
        when(github.resolveCommit(PROJECT, "refs/heads/master")).thenReturn(NEXT);
        when(github.compareCommits(PROJECT, BASE, NEXT)).thenReturn(comparison("ahead", true, List.of()));
        analyze(id, "{}").andExpect(jsonPath("$.headSha").value(NEXT));
        mvc.perform(get("/api/analyses/{id}", first)).andExpect(jsonPath("$.baseSha").value(BASE))
                .andExpect(jsonPath("$.headSha").value(HEAD)).andExpect(jsonPath("$.status").value("COMPLETED"));
        verify(github).compareCommits(PROJECT, BASE, HEAD);
        verify(github).compareCommits(PROJECT, BASE, NEXT);
    }

    @Test
    void emptyReleaseListIsNotReportedAsAllNewChanges() throws Exception {
        long id = registerProject();
        when(github.listReleases(PROJECT)).thenReturn(List.of());
        analyze(id, "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FACTS_ONLY"))
                .andExpect(jsonPath("$.baselineStatus").value("ABSENT"))
                .andExpect(jsonPath("$.compareStatus").isEmpty())
                .andExpect(jsonPath("$.report.confirmedChanges").isEmpty())
                .andExpect(jsonPath("$.report.suggestions[0].text").value("确认首次发布的版本号和发布清单"));
        enableEmptyAgent();
        analyze(id, "{}").andExpect(jsonPath("$.status").value("NO_BASELINE"));
        verify(github, never()).compareCommits(any(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"identical", "behind", "diverged"})
    void reportsComparisonStatusExplicitly(String compareStatus) throws Exception {
        long id = registerProject();
        when(github.compareCommits(PROJECT, BASE, HEAD)).thenReturn(comparison(compareStatus, true, List.of()));
        long runId = resultId(analyze(id, "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.compareStatus").value(compareStatus)));
        var detail = json.readTree(mvc.perform(get("/api/analyses/{id}", runId)).andReturn().getResponse().getContentAsByteArray());
        assertThat(detail.path("compareStatus").asText()).isEqualTo(compareStatus);
        if (!compareStatus.equals("identical")) {
            assertThat(detail.at("/report/suggestions/0/text").asText()).contains("提交关系");
            assertThat(detail.at("/report/suggestions").size()).isOne();
        }
    }

    @Test
    void storesTruncationAndUnknownFileCoverage() throws Exception {
        long id = registerProject();
        var files = IntStream.range(0, 300)
                .mapToObj(i -> new GitHubChangedFile("path-" + i, "modified", 1, 0))
                .toList();
        when(github.compareCommits(PROJECT, BASE, HEAD)).thenReturn(comparison("ahead", false, files));
        analyze(id, "{}").andExpect(jsonPath("$.coverageStatus.commits").value("INCOMPLETE"))
                .andExpect(jsonPath("$.coverageStatus.files").value("INCOMPLETE"))
                .andExpect(jsonPath("$.coverageStatus.returnedFiles").value(300));
        when(github.compareCommits(PROJECT, BASE, HEAD)).thenReturn(comparison("ahead", true, null));
        analyze(id, "{}").andExpect(jsonPath("$.coverageStatus.files").value("UNKNOWN"));
    }

    @Test
    void modelUsesOnlyThisRunsPinnedSources() throws Exception {
        long id = registerProject();
        long other = resultId(register("{\"input\":\"test/other\"}").andExpect(status().isOk()));
        String readme = "目标源码提供小组件。\n普通操作说明是运行 npm start。";
        when(github.readReadme(PROJECT, HEAD))
                .thenReturn(Optional.of(new ReadmeDocument(readme, URL + "/blob/" + HEAD + "/README.md")));
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenAnswer(call -> {
            ReportTools tools = call.getArgument(2);
            var source = tools.readReadme();
            var notes = tools.readReleaseNotes();
            assertThat(source.text()).isEqualTo(readme);
            assertThat(notes.text()).contains("beta");
            return """
                    {"confirmedChanges":[{"type":"README","text":"目标源码提供小组件。",
                    "evidenceIds":["%s"]}],"unknowns":[{"text":"安装包需实机核对"}],"suggestions":[]}
                    """.formatted(source.evidenceId());
        });
        analyze(id, "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.report.confirmedChanges[1].evidenceIds[0]").value("E3"))
                .andExpect(jsonPath("$.report.evidence[2].url").value(URL + "/blob/" + HEAD + "/README.md"))
                .andExpect(jsonPath("$.report.evidence[3].ref").value("v2-beta"))
                .andExpect(jsonPath("$.report.unknowns[0].text").value("实际下载包的内容和运行测试结果需要单独确认。"));
        mvc.perform(get("/api/repositories/{id}/analyses", other)).andExpect(jsonPath("$.length()").value(0));
        verify(github).readReadme(PROJECT, HEAD);
        verify(github, never()).readReadme(org.mockito.ArgumentMatchers.eq(OTHER), anyString());
        verify(github, never()).listReleases(OTHER);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "非 JSON",
            "{\"confirmedChanges\":[{\"text\":\"声明\",\"evidenceIds\":[\"E99\"]}],\"unknowns\":[],\"suggestions\":[]}",
            "```json\n{\"confirmedChanges\":[],\"unknowns\":[],\"suggestions\":[]}\n```\n补充说明",
            "```json\n{\"confirmedChanges\":[{\"text\":\"声明\",\"evidenceIds\":[\"E99\"]}],\"unknowns\":[],\"suggestions\":[]}\n```"
    })
    void rejectsInvalidModelReportsAndRetriesOnce(String modelOutput) throws Exception {
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenReturn(modelOutput);
        analyze(registerProject(), "{}").andExpect(jsonPath("$.status").value("FACTS_ONLY"))
                .andExpect(jsonPath("$.errorCode").value("MODEL_OUTPUT_INVALID"))
                .andExpect(jsonPath("$.report.evidence.length()").value(2));
        verify(agent).generate(any(), any(), any(), isNull());
        verify(agent).generate(any(), any(), any(), contains(modelOutput.contains("E99") ? "证据编号" : "JSON"));
    }

    @Test
    void analysisDeadlineCancelsTheModelAndKeepsFacts() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenAnswer(call -> {
            try {
                TimeUnit.SECONDS.sleep(12);
            } catch (InterruptedException stop) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return EMPTY_MODEL_REPORT;
        });
        analyze(registerProject(), "{}").andExpect(jsonPath("$.status").value("FACTS_ONLY"))
                .andExpect(jsonPath("$.errorCode").value("ANALYSIS_TIMEOUT"))
                .andExpect(jsonPath("$.headSha").value(HEAD));
        assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void upstreamFailurePersistsAsFailedWithKnownShas() throws Exception {
        long id = registerProject();
        when(github.compareCommits(PROJECT, BASE, HEAD))
                .thenThrow(new GitHubException("GITHUB_UPSTREAM", 502, "GitHub 返回上游错误"));
        JsonNode error = json.readTree(analyze(id, "{}").andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("GITHUB_UPSTREAM")).andReturn().getResponse().getContentAsByteArray());
        mvc.perform(get("/api/analyses/{id}", error.path("runId").asLong()))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.baseSha").value(BASE))
                .andExpect(jsonPath("$.headSha").value(HEAD))
                .andExpect(jsonPath("$.report").isEmpty());
    }

    @Test
    void savesOnlyExplicitSelectionAndRejectsUnknownIdAtomically() throws Exception {
        long runId = resultId(analyze(registerProject(), "{}").andExpect(status().isOk()));
        String path = "/api/analyses/" + runId + "/todos";
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(0));
        for (int repeat = 0; repeat < 2; repeat++) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"suggestionIds\":[\"s1\"]}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].suggestionId").value("s1"));
        }
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"suggestionIds\":[\"s2\",\"other\"]}")).andExpect(status().isBadRequest());
        mvc.perform(get(path)).andExpect(jsonPath("$.length()").value(1));
        assertThat(todos.count()).isOne();
    }

    @Test
    void identicalSkipsGenerationAndPersistsOnlyTheComparison() throws Exception {
        long id = registerProject();
        when(github.resolveCommit(PROJECT, "refs/heads/master")).thenReturn(BASE);
        when(github.compareCommits(PROJECT, BASE, BASE)).thenReturn(comparison("identical", true, List.of()));
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenReturn("""
                {"confirmedChanges":[{"text":"新增导出功能","evidenceIds":["E1"]}],"unknowns":[],"suggestions":[]}
                """);
        long runId = resultId(analyze(id, "{}").andExpect(jsonPath("$.report.confirmedChanges.length()").value(1)));
        mvc.perform(get("/api/analyses/{id}", runId)).andExpect(jsonPath("$.report.confirmedChanges.length()").value(1))
                .andExpect(jsonPath("$.report.confirmedChanges[0].text").value("基线与目标提交相同，没有差异。"));
        verify(agent, never()).generate(any(), any(), any(), any());
    }

    @Test
    void insufficientEvidenceStaysUnverifiedAndPreservesTheSource() throws Exception {
        var tag = new GitHubRelease("v2-beta", false, true, BETA.publishedAt(), BETA.url(),
                "一".repeat(500) + "候选原文" + "二".repeat(6000));
        when(github.listReleases(PROJECT)).thenReturn(List.of(tag));
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenAnswer(call -> {
            ReportTools tools = call.getArgument(2);
            var notes = tools.readReleaseNotes();
            return """
                    {"confirmedChanges":[{"text":"新增导出功能","evidenceIds":["%s"]},
                    {"text":"所有用例均执行成功","evidenceIds":["E1"]}],"unknowns":[],"suggestions":[]}
                    """.formatted(notes.evidenceId());
        });
        long id = registerProject();
        long run = resultId(analyze(id, "{}").andExpect(jsonPath("$.report.confirmedChanges.length()").value(1))
                .andExpect(jsonPath("$.report.unknowns.length()").value(3)));
        when(github.listReleases(PROJECT)).thenReturn(List.of(BETA));
        var detail = json.readTree(mvc.perform(get("/api/analyses/{id}", run))
                .andExpect(jsonPath("$.report.confirmedChanges.length()").value(1))
                .andExpect(jsonPath("$.report.evidence[2].truncated").value(true))
                .andExpect(jsonPath("$.report.evidence[2].capturedAt").isNotEmpty())
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(detail.at("/report/evidence/2/summary").asText()).contains("候选原文");
    }

    @Test
    void releaseAndAnalysisCheckIdentityAndRefreshCurrentBranchOnly() throws Exception {
        long id = registerProject();
        long first = resultId(analyze(id, "{}"));
        when(github.getRepository(PROJECT)).thenReturn(new GitHubRepository(41, "test/project", "trunk"));
        when(github.resolveCommit(PROJECT, "refs/heads/trunk")).thenReturn(HEAD);
        analyze(id, "{}").andExpect(jsonPath("$.defaultBranch").value("trunk"));
        mvc.perform(get("/api/repositories")).andExpect(jsonPath("$[0].defaultBranch").value("trunk"));
        when(github.getRepository(PROJECT)).thenReturn(new GitHubRepository(999, "test/project", "main"));
        mvc.perform(get("/api/repositories/{id}/releases", id)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPOSITORY_CHANGED"));
        analyze(id, "{}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPOSITORY_CHANGED"));
        mvc.perform(get("/api/analyses/{id}", first)).andExpect(jsonPath("$.defaultBranch").value("master"));
        verify(github, times(2)).listReleases(PROJECT);
    }

    @Test
    void repeatedToolReadsReuseSnapshotsAcrossModelRetries() throws Exception {
        when(github.readReadme(PROJECT, HEAD))
                .thenReturn(Optional.of(new ReadmeDocument("原文", URL + "/blob/" + HEAD + "/README.md")));
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenAnswer(call -> {
            ReportTools tools = call.getArgument(2);
            if (call.getArgument(3) == null) {
                for (int i = 0; i < 4; i++) {
                    assertThat(tools.readReadme().text()).isEqualTo("原文");
                }
                return "invalid";
            }
            assertThat(tools.readReleaseNotes().text()).contains("beta");
            return EMPTY_MODEL_REPORT;
        });
        analyze(registerProject(), "{}").andExpect(jsonPath("$.status").value("COMPLETED"));
        verify(github).readReadme(PROJECT, HEAD);
    }

    @Test
    void pinnedVersionPairRecordsRiskSignalsWithoutInferringTests() throws Exception {
        long id = registerProject();
        when(github.resolveCommit(PROJECT, "refs/tags/v2-beta")).thenReturn(HEAD);
        var files = List.of(new GitHubChangedFile("db/migration/V1.sql", "modified", 5, 4),
                new GitHubChangedFile("auth/login.java", "modified", 2, 3),
                new GitHubChangedFile("pom.xml", "modified", 1, 1));
        when(github.compareCommits(PROJECT, BASE, HEAD)).thenReturn(comparison("ahead", true, files));
        when(github.readActions(PROJECT, HEAD)).thenReturn(List.of(
                new GitHubClient.WorkflowRun("verify", "completed", "failure", URL + "/actions/runs/88")));
        var detail = json.readTree(analyze(id, "{\"baselineTag\":\"v1\",\"targetTag\":\"v2-beta\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.report.targetTag").value("v2-beta"))
                .andExpect(jsonPath("$.report.evidence[2].type").value("ACTIONS"))
                .andExpect(jsonPath("$.report.confirmedChanges.length()").value(1))
                .andReturn().getResponse().getContentAsByteArray());
        assertThat(detail.at("/report/risks").toString()).contains("Actions", "数据库", "权限", "依赖");
        verify(github, never()).resolveCommit(PROJECT, "refs/heads/master");
        analyze(id, "{\"targetTag\":\"v3\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TARGET_NOT_RELEASED"));
    }

    @Test
    void typedQuotesRequireAnExactMatchingCurrentSource() throws Exception {
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenAnswer(call -> {
            ReportTools tools = call.getArgument(2);
            var notes = tools.readReleaseNotes();
            return """
                    {"confirmedChanges":[{"type":"README","text":"旧版 beta 未包含小组件","evidenceIds":["%s"]},
                    {"type":"ACTIONS","text":"所有用例均执行成功","evidenceIds":["E1"]}],
                    "unknowns":[],"suggestions":[]}
                    """.formatted(notes.evidenceId());
        });
        analyze(registerProject(), "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.report.confirmedChanges.length()").value(1))
                .andExpect(jsonPath("$.report.unknowns.length()").value(3));
    }

    private long registerProject() throws Exception {
        return resultId(register("{\"input\":\"test/project\"}").andExpect(status().isOk()));
    }

    private ResultActions register(String body) throws Exception {
        return mvc.perform(post("/api/repositories").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions analyze(long id, String body) throws Exception {
        return mvc.perform(post("/api/repositories/{id}/analyses", id).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long resultId(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsByteArray()).path("id").asLong();
    }

    private void enableEmptyAgent() {
        when(agent.available()).thenReturn(true);
        when(agent.generate(any(), any(), any(), any())).thenReturn(EMPTY_MODEL_REPORT);
    }

    private GitHubComparison comparison(String kind, boolean complete, List<GitHubChangedFile> files) {
        var commits = "identical".equals(kind) ? List.<GitHubCommit>of()
                : List.of(new GitHubCommit(HEAD, "Update README", URL + "/commit/" + HEAD));
        return new GitHubComparison(kind, commits.size(), "behind".equals(kind) || "diverged".equals(kind) ? 2 : 0,
                commits.size() + (complete ? 0 : 8), commits, files, complete, URL + "/compare/" + BASE + "..." + HEAD);
    }
}
