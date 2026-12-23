package com.githubsteward.agent;

import static org.assertj.core.api.Assertions.assertThat;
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.githubsteward.analysis.AnalysisFacts;
import com.githubsteward.github.GitHubClient;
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
            {"confirmedChanges":[{"text":"目标源码有小组件","evidenceIds":["E1"]}],
             "unknowns":[],"suggestions":[]}
            ```
            """;

    @Test
    void realSpringAiTransportExposesOnlyTwoToolsAndReturnsPinnedReadme() throws Exception {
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
                        "model", "fixture-chat", "created", 1234, "choices", List.of(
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
            assertThat(requests.getFirst().at("/response_format/type").asText()).isEqualTo("json_object");
            assertThat(requests.getFirst().path("enable_thinking").isBoolean()).isTrue();
            assertThat(requests.getFirst().path("enable_thinking").booleanValue()).isFalse();
            assertThat(requests.getFirst().path("tools").findValuesAsText("name"))
                    .containsExactly("readReadme", "readReleaseNotes");
            for (JsonNode tool : requests.getFirst().path("tools")) {
                assertThat(tool.at("/function/parameters/properties").isEmpty()).isTrue();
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
