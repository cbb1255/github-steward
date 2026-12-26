package com.githubsteward.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class GitHubClientTest {
    private static final String API = "https://api.github.com";
    private static final String REPO = API + "/repos/test/project";
    private static final String HEAD = "c".repeat(40);
    private static final String BASE = "a".repeat(40);
    private static final RepositoryCoordinates COORDINATES = new RepositoryCoordinates("test", "project");
    private MockRestServiceServer server;
    private GitHubClient client;

    @BeforeEach
    void client() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new GitHubClient(builder);
    }

    @Test
    void fetchesOnlyPublicMetadata() {
        server.expect(requestTo(REPO)).andExpect(method(HttpMethod.GET))
                .andExpect(header("User-Agent", "github-steward-v1"))
                .andRespond(withSuccess("""
                        {"id":42,"full_name":"Test/Project","private":false,"default_branch":"main"}
                        """, MediaType.APPLICATION_JSON));
        assertThat(client.getRepository(COORDINATES)).isEqualTo(new GitHubRepository(42, "Test/Project", "main"));
        server.verify();
    }

    @Test
    void releasePaginationValidatesCanonicalRepositoryId() {
        expectReleasePage(1, "v1", API + "/repositories/42/releases?per_page=100&page=2");
        server.expect(requestTo(REPO)).andRespond(withSuccess("""
                {"id":42,"full_name":"test/project","private":false,"default_branch":"main"}
                """, MediaType.APPLICATION_JSON));
        expectReleasePage(2, "v2-beta", null);
        List<GitHubRelease> releases = client.listReleases(COORDINATES);
        assertThat(releases).extracting(GitHubRelease::tagName).containsExactly("v1", "v2-beta");
        assertThat(releases.getFirst().publishedAt()).isEqualTo(Instant.parse("2025-08-31T09:00:00Z"));
        server.verify();
    }

    @Test
    void refusesPaginationToAnotherHostOrRepository() {
        expectReleasePage(1, "v1", "https://example.com/repos/test/project/releases?page=2");
        assertCode("GITHUB_INVALID_RESPONSE", () -> client.listReleases(COORDINATES));
        server.verify();
        server.reset();

        expectReleasePage(1, "v1", API + "/repos/other/project/releases?page=2");
        assertCode("GITHUB_INVALID_RESPONSE", () -> client.listReleases(COORDINATES));
        server.verify();
    }

    @Test
    void distinguishesSuccessfulEmptyAndUpstreamFailures() {
        server.expect(requestTo(REPO + "/releases?per_page=100&page=1"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        assertThat(client.listReleases(COORDINATES)).isEmpty();
        server.verify();

        server.reset();
        server.expect(requestTo(REPO + "/releases?per_page=100&page=1"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).header("X-RateLimit-Remaining", "0")
                        .header("Retry-After", "30"));
        assertThatThrownBy(() -> client.listReleases(COORDINATES)).isInstanceOfSatisfying(GitHubException.class, error -> {
            assertThat(error.code()).isEqualTo("GITHUB_RATE_LIMITED");
            assertThat(error.httpStatus()).isEqualTo(429);
            assertThat(error.retryAfterSeconds()).isEqualTo(30);
        });
        server.verify();
    }

    @Test
    void mapsForbiddenTimeoutMissingAndServerError() {
        server.expect(requestTo(REPO)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        server.expect(requestTo(REPO)).andRespond(withException(new SocketTimeoutException("transport fixture")));
        server.expect(requestTo(REPO)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(REPO)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertCode("GITHUB_FORBIDDEN", () -> client.getRepository(COORDINATES));
        assertCode("GITHUB_TIMEOUT", () -> client.getRepository(COORDINATES));
        assertCode("REPOSITORY_UNAVAILABLE", () -> client.getRepository(COORDINATES));
        assertCode("GITHUB_UPSTREAM", () -> client.getRepository(COORDINATES));
        server.verify();
    }

    @Test
    void encodesRefsAndPinsReadmeToSha() {
        server.expect(requestTo(REPO + "/commits/refs%2Fheads%2Ffeature%2Fdemo"))
                .andRespond(withSuccess("{\"sha\":\"" + HEAD + "\"}", MediaType.APPLICATION_JSON));
        String body = Base64.getEncoder().encodeToString("目标源码包含小组件".getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo(REPO + "/readme?ref=" + HEAD))
                .andRespond(withSuccess("""
                        {"encoding":"base64","path":"docs/Read me.md","content":"%s"}
                        """.formatted(body), MediaType.APPLICATION_JSON));
        assertThat(client.resolveCommit(COORDINATES, "refs/heads/feature/demo")).isEqualTo(HEAD);
        assertThat(client.readReadme(COORDINATES, HEAD)).contains(new ReadmeDocument(
                "目标源码包含小组件", "https://github.com/test/project/blob/" + HEAD + "/docs/Read%20me.md"));
        server.verify();
    }

    @Test
    void onlyUsesFirstFilePageAndChecksCommitPagination() {
        String compare = REPO + "/compare/" + BASE + "..." + HEAD;
        var first = withSuccess("""
                {"status":"ahead","ahead_by":2,"behind_by":0,"total_commits":2,
                 "commits":[{"sha":"%s","commit":{"message":"first"}}],
                 "files":[{"filename":"README.md","status":"modified","additions":2,"deletions":1}]}
                """.formatted(BASE), MediaType.APPLICATION_JSON)
                .header("Link", "<" + compare + "?per_page=100&page=2>; rel=\"next\"");
        server.expect(requestTo(compare + "?per_page=100&page=1")).andRespond(first);
        server.expect(requestTo(compare + "?per_page=100&page=2")).andRespond(withSuccess("""
                {"commits":[{"sha":"%s","commit":{"message":"second"}}]}
                """.formatted(HEAD), MediaType.APPLICATION_JSON));
        var result = client.compareCommits(COORDINATES, BASE, HEAD);
        assertThat(result.commitsComplete()).isTrue();
        assertThat(result.commits()).extracting(GitHubCommit::sha).containsExactly(BASE, HEAD);
        assertThat(result.files()).extracting(GitHubChangedFile::path).containsExactly("README.md");
        server.verify();
    }

    @Test
    void readmeNotFoundIsEmptyButRateLimitIsNot() {
        server.expect(requestTo(REPO + "/readme?ref=" + HEAD)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(REPO + "/readme?ref=" + HEAD)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        assertThat(client.readReadme(COORDINATES, HEAD)).isEmpty();
        assertCode("GITHUB_RATE_LIMITED", () -> client.readReadme(COORDINATES, HEAD));
        server.verify();
    }

    @Test
    void acceptsEmptyTitlesButRequiresCommitMetadata() {
        String compare = REPO + "/compare/" + BASE + "..." + HEAD + "?per_page=100&page=1";
        for (String message : List.of("\"normal\"", "\"\"", "\"   \"", "null")) {
            server.expect(requestTo(compare)).andRespond(withSuccess("""
                    {"status":"ahead","ahead_by":1,"behind_by":0,"total_commits":1,
                     "commits":[{"sha":"%s","commit":{"message":%s}}],"files":[]}
                    """.formatted(HEAD, message), MediaType.APPLICATION_JSON));
        }
        for (String expected : List.of("normal", "", "   ")) {
            assertThat(client.compareCommits(COORDINATES, BASE, HEAD).commits().getFirst().message()).isEqualTo(expected);
        }
        assertCode("GITHUB_INVALID_RESPONSE", () -> client.compareCommits(COORDINATES, BASE, HEAD));
        server.verify();
    }

    @Test
    void explainsEmptyAndMovedRepositories() {
        server.expect(requestTo(REPO + "/commits/main")).andRespond(withStatus(HttpStatus.CONFLICT));
        server.expect(requestTo(REPO)).andRespond(withStatus(HttpStatus.MOVED_PERMANENTLY));
        assertCode("GITHUB_EMPTY_REPOSITORY", () -> client.resolveCommit(COORDINATES, "main"));
        assertCode("GITHUB_REPOSITORY_MOVED", () -> client.getRepository(COORDINATES));
        server.verify();
    }

    @Test
    void authorizedReadsKeepFirstComparisonPageWhenRateLimited() {
        var builder = RestClient.builder();
        var mock = MockRestServiceServer.bindTo(builder).build();
        var authorized = new GitHubClient(builder, "test-token");
        String comparison = REPO + "/compare/" + BASE + "..." + HEAD;
        mock.expect(requestTo(comparison + "?per_page=100&page=1")).andExpect(header("Authorization", "Bearer test-token"))
                .andRespond(withSuccess("""
                    {"status":"ahead","ahead_by":2,"behind_by":0,"total_commits":2,
                     "commits":[{"sha":"%s","commit":{"message":"first"}}],
                     "files":[{"filename":"Test.java","status":"added","patch":"+example","additions":1,"deletions":0}]}
                    """.formatted(HEAD), MediaType.APPLICATION_JSON)
                        .header("Link", "<" + comparison + "?per_page=100&page=2>; rel=\"next\""));
        mock.expect(requestTo(comparison + "?per_page=100&page=2"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "63"));
        var result = authorized.compareCommits(COORDINATES, BASE, HEAD);
        assertThat(result.commitsComplete()).isFalse();
        assertThat(result.interruptedReason()).contains("63");
        assertThat(result.commits()).hasSize(1);
        assertThat(result.files().getFirst().patch()).isEqualTo("+example");
        mock.verify();
    }

    @Test
    void codeDiscussionAndWorkflowReadsStayPinnedToTheRepository() {
        server.expect(requestTo(REPO + "/contents/src/Test%20file.java?ref=" + HEAD)).andRespond(withSuccess("""
                {"type":"file","path":"src/Test file.java","encoding":"base64","content":"YWJj"}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(REPO + "/commits/" + HEAD)).andRespond(withSuccess("""
                {"sha":"%s","commit":{"message":"fix #45"},"stats":{"additions":2,"deletions":1}}
                """.formatted(HEAD), MediaType.APPLICATION_JSON));
        server.expect(requestTo(REPO + "/commits/" + HEAD + "/pulls")).andRespond(withSuccess("""
                [{"number":51,"title":"PR","state":"closed","body":"fix #45"}]
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(REPO + "/issues/45")).andRespond(withSuccess("""
                {"number":45,"title":"Issue","state":"open"}
                """, MediaType.APPLICATION_JSON));
        String actions = REPO + "/actions/runs?head_sha=" + HEAD + "&per_page=10";
        for (String sha : List.of(HEAD, BASE)) {
            server.expect(requestTo(actions)).andRespond(withSuccess("""
                    {"workflow_runs":[{"id":992,"name":"test","status":"completed","conclusion":"success","head_sha":"%s"}]}
                    """.formatted(sha), MediaType.APPLICATION_JSON));
        }
        var file = client.readSource(COORDINATES, HEAD, "src/Test file.java");
        assertThat(file.text()).isEqualTo("abc");
        assertThat(file.url()).endsWith("/blob/" + HEAD + "/src/Test%20file.java");
        assertThat(client.readCommit(COORDINATES, HEAD).text()).contains("fix #45", "+2 / -1");
        assertThat(client.readPullRequests(COORDINATES, HEAD).getFirst().url()).endsWith("/pull/51");
        assertThat(client.readIssue(COORDINATES, 45).url()).endsWith("/issues/45");
        assertThat(client.readActions(COORDINATES, HEAD).getFirst().conclusion()).isEqualTo("success");
        assertCode("GITHUB_INVALID_RESPONSE", () -> client.readActions(COORDINATES, HEAD));
        server.verify();
    }

    private void expectReleasePage(int page, String tag, String next) {
        var response = withSuccess("""
                [{"tag_name":"%s","draft":false,"prerelease":false,
                  "published_at":"2025-08-31T09:00:00Z","body":null}]
                """.formatted(tag), MediaType.APPLICATION_JSON);
        if (next != null) response.header("Link", "<" + next + ">; rel=\"next\"");
        server.expect(requestTo(REPO + "/releases?per_page=100&page=" + page)).andRespond(response);
    }

    private void assertCode(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(GitHubException.class, error ->
                assertThat(error.code()).isEqualTo(code));
    }
}
