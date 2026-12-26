package com.githubsteward.todo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.analysis.AnalysisHistoryService;
import com.githubsteward.analysis.ReleaseAnalysisService;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubComparison;
import com.githubsteward.github.GitHubRelease;
import com.githubsteward.github.GitHubRepository;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:steward-todos;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TodoControllerTest {
    private static final String FULL_NAME = "fixture/test";
    private static final RepositoryCoordinates REPO = new RepositoryCoordinates("fixture", "test");
    private static final String SHA = "a".repeat(40);
    private static final String URL = "https://github.com/fixture/test";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RepositoryService repositories;
    @Autowired AnalysisHistoryService history;
    @Autowired ReleaseAnalysisService analyses;
    @Autowired TodoService todos;
    @Autowired JdbcTemplate db;
    @MockitoBean GitHubClient github;
    @MockitoBean IssueGateway issues;
    private long repoId;
    private long runId;
    private String path;

    @BeforeEach
    void fixture() {
        // Each test needs its own history, including the model-configuration cache.
        db.update("DELETE FROM todos");
        db.update("DELETE FROM analysis_runs");
        when(github.getRepository(REPO)).thenReturn(new GitHubRepository(11, FULL_NAME, "main"));
        when(github.listReleases(REPO)).thenReturn(List.of(new GitHubRelease("v1", false, false,
                Instant.parse("2025-01-01T00:00:00Z"), URL + "/releases/tag/v1", null)));
        when(github.resolveCommit(REPO, "refs/tags/v1")).thenReturn(SHA);
        when(github.resolveCommit(REPO, "refs/heads/main")).thenReturn(SHA);
        when(github.compareCommits(REPO, SHA, SHA)).thenReturn(new GitHubComparison(
                "identical", 0, 0, 0, List.of(), List.of(), true, URL + "/compare/" + SHA + "..." + SHA));
        repoId = repositories.register(FULL_NAME).getId();
        runId = analyses.generateReport(repoId, null).detail().id();
        Todo item = todos.saveSelected(runId, List.of("s1")).getFirst();
        path = "/api/analyses/" + runId + "/todos/" + item.getId();
    }

    @Test
    void supportsCompletionUndoArchiveAndRestore() throws Exception {
        for (String value : List.of("DONE", "OPEN", "ARCHIVED")) {
            send("/status", Map.of("status", value)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value(value));
            assertThat(todos.list(runId).getFirst().getStatus()).isEqualTo(value);
        }
        send("/status", Map.of("status", "DONE")).andExpect(status().isBadRequest());
        send("/status", Map.of("status", "OPEN")).andExpect(status().isOk());
        send("/status", Map.of("status", "OTHER")).andExpect(status().isBadRequest());
    }

    @Test
    void previewRequiresExactConfirmationAndDoesNotDuplicateIssues() throws Exception {
        var preview = json.readTree(mvc.perform(get(path + "/issue")).andExpect(status().isOk())
                .andExpect(jsonPath("$.repository").value(FULL_NAME))
                .andReturn().getResponse().getContentAsByteArray());
        var request = Map.of("preview", preview, "confirmed", true, "token", "test-only");
        send("/issue", Map.of("preview", preview, "token", "test-only")).andExpect(status().isBadRequest());
        send("/issue", Map.of("preview", Map.of("title", "changed"), "token", "test-only", "confirmed", true))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(issues);
        when(issues.create(FULL_NAME, preview.path("title").asText(), preview.path("body").asText(), "test-only"))
                .thenReturn(new IssueGateway.Issue(42, "open"));
        send("/issue", request).andExpect(status().isOk()).andExpect(jsonPath("$.issueNumber").value(42));
        send("/issue", request).andExpect(status().isConflict());
        verify(issues).create(eq(FULL_NAME), anyString(), anyString(), eq("test-only"));
        when(issues.read(FULL_NAME, 42)).thenReturn(new IssueGateway.Issue(42, "closed"));
        send("/issue/link", Map.of("number", 42)).andExpect(status().isOk())
                .andExpect(jsonPath("$.issueState").value("closed"));
        assertThat(todos.list(runId).getFirst().getIssueState()).isEqualTo("closed");
    }

    @Test
    void ambiguousWriteBlocksBlindRetryButPermitsLinking() throws Exception {
        var preview = json.readTree(mvc.perform(get(path + "/issue")).andReturn().getResponse().getContentAsByteArray());
        var request = Map.of("preview", preview, "confirmed", true, "token", "test-only");
        when(issues.create(eq(FULL_NAME), anyString(), anyString(), eq("test-only")))
                .thenThrow(new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_UNVERIFIED", "timeout"));
        send("/issue", request).andExpect(status().isBadGateway());
        send("/issue", request).andExpect(status().isConflict());
        assertThat(todos.list(runId).getFirst().getIssueState()).isEqualTo("CHECK_REQUIRED");
        when(issues.read(FULL_NAME, 39)).thenReturn(new IssueGateway.Issue(39, "open"));
        send("/issue/link", Map.of("number", 39)).andExpect(status().isOk());
        assertThat(todos.list(runId).getFirst().getIssueNumber()).isEqualTo(39);
    }

    @Test
    void repositoryReassignmentPreventsPublishing() throws Exception {
        var preview = json.readTree(mvc.perform(get(path + "/issue")).andReturn().getResponse().getContentAsByteArray());
        when(github.getRepository(REPO)).thenReturn(new GitHubRepository(55, FULL_NAME, "main"));
        send("/issue", Map.of("preview", preview, "confirmed", true, "token", "test-only"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("REPOSITORY_CHANGED"));
        verify(issues, never()).create(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void keysetPaginationSurvivesTiesAndInsertsAndDoesNotLoadReportJson() throws Exception {
        long b = analyses.generateReport(repoId, null).detail().id();
        long c = analyses.generateReport(repoId, null).detail().id();
        db.update("UPDATE analysis_runs SET created_at=CURRENT_TIMESTAMP WHERE id IN (?,?,?)", runId, b, c);
        String url = "/api/repositories/" + repoId + "/analyses?limit=";
        mvc.perform(get(url + "2")).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(c))
                .andExpect(jsonPath("$[1].id").value(b)).andExpect(jsonPath("$[0].report").doesNotExist());
        analyses.generateReport(repoId, null);
        mvc.perform(get(url + "1&before=" + b)).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(runId));
        mvc.perform(get(url + "101")).andExpect(status().isBadRequest());
        mvc.perform(get(url + "2&before=-1")).andExpect(status().isBadRequest());
    }

    @Test
    void reuseMatchesTargetAndModelAndManualRefreshKeepsOldHistory() {
        var result = analyses.generateReport(repoId, null, null, true);
        assertThat(result.reused()).isTrue();
        assertThat(result.detail().id()).isEqualTo(runId);
        var tagRun = analyses.generateReport(repoId, null, "v1", true);
        assertThat(tagRun.reused()).isFalse();
        assertThat(tagRun.detail().report().targetTag()).isEqualTo("v1");
        assertThat(analyses.generateReport(repoId, null, null, true).detail().id()).isEqualTo(runId);
        db.update("UPDATE analysis_runs SET model_config='retired' WHERE id=?", runId);
        var fresh = analyses.generateReport(repoId, null, null, true);
        assertThat(fresh.reused()).isFalse();
        assertThat(history.get(runId).id()).isEqualTo(runId);
    }

    private ResultActions send(String suffix, Object body) throws Exception {
        return mvc.perform(post(path + suffix).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }
}
