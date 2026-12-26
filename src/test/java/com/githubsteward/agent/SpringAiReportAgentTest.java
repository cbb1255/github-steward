package com.githubsteward.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.analysis.AnalysisFacts;
import com.githubsteward.github.GitHubChangedFile;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubCommit;
import com.githubsteward.github.GitHubComparison;
import com.githubsteward.github.GitHubRelease;
import com.githubsteward.github.ReadmeDocument;
import com.githubsteward.github.RepositoryCoordinates;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SpringAiReportAgentTest {
    private static final String SHA = "b".repeat(40);
    private static final String FINAL_TEXT = """
            ```json
            {"confirmedChanges":[{"type":"README","text":"目标源码有小组件","evidenceIds":["E1"]}],
             "unknowns":[],"suggestions":[]}
            ```
            """;

    @Test
    void promptReportsSamplingAndDistinguishesFileStateFromName() {
        var agent = new SpringAiReportAgent(new MockEnvironment(), new ObjectMapper());
        var added = sampledFacts("added", 4, 0);
        var removed = sampledFacts("removed", 0, 4);
        var evidence = new EvidenceRegistry();
        String context = agent.context(added, evidence, null);
        assertThat(context).contains("\"returnedCommits\":9", "\"returnedFiles\":16",
                "title-7", "file-14", "\"status\":\"added\"", "\"additions\":4")
                .doesNotContain("title-8", "file-15");
        assertThat(agent.context(removed, evidence, null)).isNotEqualTo(context)
                .contains("\"status\":\"removed\"", "\"deletions\":4");
        var tools = new ReportTools(mock(GitHubClient.class), new RepositoryCoordinates("test", "repo"), added, evidence);
        assertThat(tools.modelCommits()).isZero();
        for (int i = 0; i < 6; i++) {
            tools.startCall();
            tools.finishCall(null);
        }
        assertThat(tools.usage().inputTokens()).isNull();
        assertThat(tools.modelCommits()).isEqualTo(8);
        assertThat(tools.modelFiles()).isEqualTo(15);
        assertThatThrownBy(tools::startCall).isInstanceOf(ReportAgent.Failure.class);
    }

    @Test
    void toolsFollowOnlyIndexedChangesAndLinkedIssues() {
        var repo = new RepositoryCoordinates("test", "repo");
        var client = mock(GitHubClient.class);
        var facts = sampledFacts("removed", 0, 4);
        var evidence = new EvidenceRegistry();
        var tools = new ReportTools(client, repo, facts, evidence);
        when(client.readSource(repo, facts.baseSha(), "file-0")).thenReturn(new ReadmeDocument(
                "archived code", "https://github.com/test/repo/blob/" + facts.baseSha() + "/file-0"));
        when(client.readPullRequests(repo, SHA)).thenReturn(List.of(
                new ReadmeDocument("closes #98", "https://github.com/test/repo/pull/999")));
        when(client.readIssue(repo, 98)).thenReturn(new ReadmeDocument(
                "issue body", "https://github.com/test/repo/issues/98"));
        assertThat(tools.read("readIssue", 98).status()).isEqualTo("UNRELATED_ISSUE");
        assertThat(tools.read("readSource", 15).status()).isEqualTo("INVALID_FILE_INDEX");
        assertThat(tools.read("readDiff", 0).text()).contains("-archived code");
        assertThat(tools.read("readSource", 0).ref()).isEqualTo(facts.baseSha());
        assertThat(tools.read("readPullRequests", 0).text()).contains("closes #98");
        assertThat(tools.read("readIssue", 98).text()).isEqualTo("issue body");
        assertThat(tools.read("readIssue", 98).text()).isEqualTo("issue body");
        verify(client).readIssue(repo, 98);
    }

    private AnalysisFacts sampledFacts(String status, int additions, int deletions) {
        String url = "https://github.com/test/repo";
        var commits = IntStream.range(0, 9).mapToObj(index ->
                new GitHubCommit(SHA, "title-" + index, url + "/commit/" + SHA)).toList();
        var files = IntStream.range(0, 16).mapToObj(index ->
                new GitHubChangedFile("file-" + index, status, additions, deletions, "-archived code", false)).toList();
        var comparison = new GitHubComparison("ahead", 9, 0, 9, commits, files, true, url + "/compare/fixture");
        return new AnalysisFacts("main", AnalysisFacts.BaselineStatus.SELECTED, new GitHubRelease(
                "v1", false, false, Instant.EPOCH, url + "/releases/tag/v1", "初版"), "a".repeat(40), SHA, comparison);
    }

    @Test
    void realSpringAiTransportRestrictsToolsAndReturnsPinnedReadme() throws Exception {
        var mapper = new ObjectMapper();
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                JsonNode incoming = mapper.readTree(exchange.getRequestBody());
                requests.add(incoming);
                boolean first = requests.size() == 1;
                var reply = first ? Map.of(
                        "role", "assistant", "content", "",
                        "tool_calls", List.of(Map.of("id", "call_readme", "type", "function",
                                "function", Map.of("name", "readReadme", "arguments", "{}"))))
                        : Map.of("role", "assistant", "content", FINAL_TEXT);
                byte[] bytes = mapper.writeValueAsBytes(Map.of("id", "test-completion", "object", "chat.completion",
                        "model", "fixture-chat", "created", 1234,
                        "usage", Map.of("prompt_tokens", 12, "completion_tokens", 6, "total_tokens", 18),
                        "choices", List.of(
                                Map.of("index", 0, "message", reply, "finish_reason", first ? "tool_calls" : "stop"))));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var env = new MockEnvironment().withProperty("steward.ai.enabled", "true")
                    .withProperty("spring.ai.openai.api-key", "local-test")
                    .withProperty("spring.ai.openai.base-url", "http://127.0.0.1:" + server.getAddress().getPort())
                    .withProperty("spring.ai.openai.chat.options.model", "fixture-chat")
                    .withProperty("steward.ai.enable-thinking", "false");
            var agent = new SpringAiReportAgent(env, mapper);
            var facts = new AnalysisFacts("main", AnalysisFacts.BaselineStatus.SELECTED,
                    new GitHubRelease("v1", false, false, Instant.EPOCH,
                            "https://github.com/fixture/project/releases/tag/v1", "初版说明"),
                    "a".repeat(40), SHA, null);
            var evidence = new EvidenceRegistry();
            var repository = new RepositoryCoordinates("fixture", "project");
            var github = mock(GitHubClient.class);
            when(github.readReadme(repository, SHA)).thenReturn(Optional.of(
                    new ReadmeDocument("目标源码有小组件", "https://github.com/fixture/project/blob/" + SHA + "/README.md")));
            var tools = new ReportTools(github, repository, facts, evidence);
            var generated = new ReportOutputValidator(mapper).validate(agent.generate(facts, evidence, tools, null), evidence, facts);
            assertThat(generated.confirmedChanges()).singleElement().satisfies(item ->
                    assertThat(item.evidenceIds()).containsExactly("E1"));
            verify(github).readReadme(repository, SHA);
            assertThat(tools.trace()).singleElement().satisfies(item -> assertThat(item.ref()).isEqualTo(SHA));
            assertThat(requests).hasSize(2);
            assertThat(tools.usage().inputTokens()).isEqualTo(24);
            assertThat(tools.usage().outputTokens()).isEqualTo(12);
            assertThat(tools.usage().rounds()).hasSize(2);
            assertThat(requests.getFirst().at("/response_format/type").asText()).isEqualTo("json_object");
            assertThat(requests.getFirst().path("enable_thinking").isBoolean()).isTrue();
            assertThat(requests.getFirst().path("enable_thinking").booleanValue()).isFalse();
            assertThat(requests.getFirst().path("tools").findValuesAsText("name"))
                    .containsExactly("readReadme", "readReleaseNotes", "readDiff", "readSource",
                            "readCommit", "readPullRequests", "readIssue");
            for (JsonNode tool : requests.getFirst().path("tools")) {
                String name = tool.at("/function/name").asText();
                var properties = tool.at("/function/parameters/properties");
                if (name.equals("readReadme") || name.equals("readReleaseNotes")) {
                    assertThat(properties.isEmpty()).isTrue();
                } else {
                    assertThat(properties.path("index").path("type").asText()).isEqualTo("integer");
                    assertThat(properties.size()).isOne();
                }
            }
            JsonNode reply = requests.get(1).path("messages").get(3);
            assertThat(reply.path("role").asText()).isEqualTo("tool");
            assertThat(reply.path("tool_call_id").asText()).isEqualTo("call_readme");
            assertThat(reply.path("content").asText().getBytes(StandardCharsets.UTF_8)).isNotEmpty();
            assertThat(mapper.readTree(reply.path("content").asText()).path("evidenceId").asText()).isEqualTo("E1");
        } finally {
            server.stop(0);
        }
    }
}
