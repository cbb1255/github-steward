package com.githubsteward.todo;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class IssueGateway {
    private final RestClient rest;

    public IssueGateway() {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(8));
        rest = build(RestClient.builder().requestFactory(factory));
    }

    IssueGateway(RestClient.Builder builder) {
        rest = build(builder);
    }

    private RestClient build(RestClient.Builder builder) {
        return builder.baseUrl("https://api.github.com/repos/")
                .defaultHeader(HttpHeaders.USER_AGENT, "github-steward")
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json").build();
    }

    Issue create(String repo, String title, String body, String token) {
        return send(rest.post().uri(repo + "/issues").headers(h -> h.setBearerAuth(token))
                .body(Map.of("title", title, "body", body)), null);
    }

    Issue read(String repo, long number) {
        return send(rest.get().uri(repo + "/issues/{number}", number), number);
    }

    private Issue send(RestClient.RequestHeadersSpec<?> request, Long expected) {
        try {
            var response = request.retrieve().toEntity(JsonNode.class);
            JsonNode item = response.getBody();
            if (response.getStatusCode().is2xxSuccessful() && item != null && !item.has("pull_request")
                    && item.path("number").isIntegralNumber() && item.path("number").canConvertToLong()
                    && item.path("number").asLong() > 0
                    && (expected == null || item.path("number").asLong() == expected)) {
                String state = item.path("state").asText();
                if (state.equals("open") || state.equals("closed")) {
                    return new Issue(item.path("number").asLong(), state);
                }
            }
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().is4xxClientError()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ISSUE_REJECTED", "GitHub 拒绝了操作，请核对编号、令牌权限和仓库设置");
            }
        } catch (RestClientException error) {
            // A timeout cannot tell us whether GitHub has accepted a write.
        }
        throw new ApiException(HttpStatus.BAD_GATEWAY, "ISSUE_UNVERIFIED", expected == null
                ? "无法确认创建结果，请先在 GitHub 核查并关联已有编号" : "无法核对 Issue，请检查编号或稍后重试");
    }

    record Issue(long number, String state) {}
}
