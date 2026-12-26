package com.githubsteward;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.githubsteward.analysis.AnalysisHistoryService;
import com.githubsteward.analysis.ReleaseAnalysisService;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubComparison;
import com.githubsteward.github.GitHubRelease;
import com.githubsteward.github.GitHubRepository;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.todo.TodoService;
import com.githubsteward.web.ApiException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

class MysqlWorkflowIT {
    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);
    private static final String URL = "https://github.com/fixture/mysql";
    private static final RepositoryCoordinates COORDINATES = new RepositoryCoordinates("fixture", "mysql");

    @Test
    void migratesPersistsAndSerializesConcurrentTodoConfirmation() throws Exception {
        String url = System.getenv("STEWARD_IT_JDBC_URL");
        assertThat(url).matches("jdbc:mysql://[^/]+/github_steward_it(?:_[a-z0-9_]+)?(?:\\?.*)?");
        long repositoryId;
        long runId;
        try (var first = open()) {
            assertThat(first.getBean(Flyway.class).info().applied()).hasSize(3);
            var repositories = first.getBean(RepositoryService.class);
            repositoryId = repositories.register("fixture/mysql").getId();
            assertThat(repositories.register("https://github.com/fixture/mysql").getId()).isEqualTo(repositoryId);
            var run = first.getBean(ReleaseAnalysisService.class).generateReport(repositoryId, null);
            assertThat(run.httpStatus()).isEqualTo(200);
            assertThat(run.detail().headSha()).isEqualTo(HEAD);
            assertThat(run.detail().report().suggestions()).singleElement().satisfies(item ->
                    assertThat(item.text()).contains("基线与目标"));
            runId = run.detail().id();

            var todos = first.getBean(TodoService.class);
            assertThat(todos.list(runId)).isEmpty();
            assertThat(saveConcurrently(todos, runId)).hasSize(6).containsOnly(todos.list(runId).getFirst().getId());
            assertThat(todos.list(runId)).hasSize(1);
            todos.changeStatus(runId, todos.list(runId).getFirst().getId(), "DONE");
            assertThatThrownBy(() -> todos.saveSelected(runId, List.of("s1", "unknown")))
                    .isInstanceOf(ApiException.class);
            assertThat(todos.list(runId)).hasSize(1);
        }
        try (var second = open()) {
            assertThat(second.getBean(Flyway.class).info().applied()).hasSize(3);
            var history = second.getBean(AnalysisHistoryService.class);
            assertThat(history.list(repositoryId)).anyMatch(run -> run.id() == runId && HEAD.equals(run.headSha()));
            var detail = history.get(runId);
            assertThat(detail.baseSha()).isEqualTo(BASE);
            assertThat(detail.compareStatus()).isEqualTo("identical");
            assertThat(detail.report().confirmedChanges().getFirst().text()).contains("没有差异");
            assertThat(second.getBean(TodoService.class).list(runId)).singleElement().satisfies(todo -> {
                assertThat(todo.getSuggestionId()).isEqualTo("s1");
                assertThat(todo.getText()).contains("核对");
                assertThat(todo.getStatus()).isEqualTo("DONE");
            });
            verifyNoInteractions(second.getBean(GitHubClient.class));
        }
    }

    private List<Long> saveConcurrently(TodoService todos, long runId) throws Exception {
        try (var pool = Executors.newFixedThreadPool(6)) {
            var start = new CountDownLatch(1);
            var futures = new ArrayList<Future<Long>>();
            for (int worker = 0; worker < 6; worker++) {
                futures.add(pool.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent test failed to start");
                    return todos.saveSelected(runId, List.of("s1")).getFirst().getId();
                }));
            }
            start.countDown();
            var ids = new ArrayList<Long>();
            for (var future : futures) ids.add(future.get(15, TimeUnit.SECONDS));
            return ids;
        }
    }

    private ConfigurableApplicationContext open() {
        return new SpringApplicationBuilder(GithubStewardApplication.class, Fixtures.class)
                .profiles("mysql-it")
                .web(WebApplicationType.NONE)
                .run();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean
        @Primary
        GitHubClient githubFixture() {
            var github = mock(GitHubClient.class);
            when(github.getRepository(COORDINATES)).thenReturn(new GitHubRepository(92, "fixture/mysql", "main"));
            when(github.listReleases(COORDINATES)).thenReturn(List.of(new GitHubRelease("v1", false, false,
                    Instant.parse("2025-01-01T00:00:00Z"), URL + "/releases/tag/v1", null)));
            when(github.resolveCommit(COORDINATES, "refs/tags/v1")).thenReturn(BASE);
            when(github.resolveCommit(COORDINATES, "refs/heads/main")).thenReturn(HEAD);
            when(github.compareCommits(COORDINATES, BASE, HEAD)).thenReturn(new GitHubComparison(
                    "identical", 0, 0, 0, List.of(), List.of(), true, URL + "/compare/" + BASE + "..." + HEAD));
            return github;
        }
    }
}
