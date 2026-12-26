package com.githubsteward.github;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class GitHubClient {
    private static final String API_HOST = "api.github.com";
    private static final String API = "https://" + API_HOST;
    private static final Pattern NEXT = Pattern.compile("<([^>]+)>\\s*;\\s*rel=\"next\"");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}(?:[0-9a-f]{24})?");
    private static final Set<String> COMPARISON_STATUSES = Set.of("ahead", "behind", "diverged", "identical");
    private static final int RELEASE_PAGE_LIMIT = 60;
    private static final int COMPARISON_PAGE_LIMIT = 4;

    private final RestClient rest;

    @Autowired
    public GitHubClient(@Value("${steward.github.token:${GITHUB_READ_TOKEN:}}") String token) {
        this(productionBuilder(), token);
    }

    GitHubClient(RestClient.Builder builder) {
        this(builder, "");
    }

    GitHubClient(RestClient.Builder builder, String token) {
        if (!token.isBlank()) {
            builder.defaultHeaders(headers -> headers.setBearerAuth(token.strip()));
        }
        rest = builder.defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader(HttpHeaders.USER_AGENT, "github-steward-v1")
                .build();
    }

    private static RestClient.Builder productionBuilder() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(8));
        return RestClient.builder().requestFactory(factory);
    }

    public GitHubRepository getRepository(RepositoryCoordinates repo) {
        JsonNode body;
        try {
            body = get(endpoint(repo, "", Map.of())).getBody();
        } catch (GitHubException error) {
            if (error.httpStatus() == 404) {
                throw unavailableRepository();
            }
            throw error;
        }
        if (flag(body, "private") || (body.hasNonNull("visibility")
                && !"public".equals(body.path("visibility").asText()))) {
            throw unavailableRepository();
        }
        JsonNode id = body.path("id");
        var name = requiredText(body, "full_name");
        var branch = requiredText(body, "default_branch");
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0
                || name.length() > 180 || branch.length() > 512) {
            throw invalidResponse();
        }
        try {
            RepositoryInputParser.parse(name);
        } catch (IllegalArgumentException error) {
            throw invalidResponse();
        }
        return new GitHubRepository(id.longValue(), name, branch);
    }

    public List<GitHubRelease> listReleases(RepositoryCoordinates repo) {
        var releases = new ArrayList<GitHubRelease>();
        URI first = page(repo, "/releases", Map.of(), 1);
        var identity = new PageIdentity(repo, first.getRawPath(), "/releases");
        for (int number = 1; number <= RELEASE_PAGE_LIMIT; number++) {
            var result = get(page(repo, "/releases", Map.of(), number));
            for (JsonNode release : array(result.getBody())) {
                String tag = requiredText(release, "tag_name");
                if (tag.length() > 512) {
                    throw invalidResponse();
                }
                String url = publicUrl(repo).pathSegment("releases", "tag", "{tag}").encode().buildAndExpand(tag).toUriString();
                releases.add(new GitHubRelease(tag, flag(release, "draft"), flag(release, "prerelease"),
                        publishedAt(release), url, optionalText(release, "body")));
            }
            if (!hasNext(result.getHeaders(), identity, number + 1)) {
                return List.copyOf(releases);
            }
        }
        throw new GitHubException("GITHUB_RELEASE_PAGE_LIMIT", 502, "发布分页超过读取上限，请稍后重试");
    }

    public String resolveCommit(RepositoryCoordinates repo, String ref) {
        URI uri = endpoint(repo, "/commits/{ref}", Map.of("ref", ref));
        return sha(get(uri).getBody());
    }

    public GitHubComparison compareCommits(RepositoryCoordinates repo, String baseSha, String headSha) {
        if (!SHA.matcher(baseSha).matches() || !SHA.matcher(headSha).matches()) {
            throw new IllegalArgumentException("比较需要两个完整的提交 SHA");
        }
        String path = "/compare/" + baseSha + "..." + headSha;
        var identity = new PageIdentity(repo, page(repo, path, Map.of(), 1).getRawPath(), path);
        var commits = new ArrayList<GitHubCommit>();
        var first = get(page(repo, path, Map.of(), 1));
        JsonNode details = first.getBody();
        String status = requiredText(details, "status");
        if (!COMPARISON_STATUSES.contains(status)) {
            throw invalidResponse();
        }
        var files = files(details.get("files"));
        addCommits(repo, details, commits);
        var current = first;
        boolean next = true;
        String interruptedReason = null;
        try {
            next = hasNext(current.getHeaders(), identity, 2);
            for (int number = 2; next && number <= COMPARISON_PAGE_LIMIT; number++) {
                current = get(page(repo, path, Map.of(), number));
                addCommits(repo, current.getBody(), commits);
                next = hasNext(current.getHeaders(), identity, number + 1);
            }
        } catch (GitHubException error) {
            if (error.httpStatus() != 429) throw error;
            interruptedReason = error.getMessage();
        }
        String url = publicUrl(repo).path(path).build().toUriString();
        return new GitHubComparison(status, count(details, "ahead_by"), count(details, "behind_by"),
                count(details, "total_commits"), List.copyOf(commits), files, !next, url, interruptedReason);
    }

    public Optional<ReadmeDocument> readReadme(RepositoryCoordinates repo, String headSha) {
        if (!SHA.matcher(headSha).matches()) {
            throw new IllegalArgumentException("README 需要固定提交 SHA");
        }
        var uri = apiUrl(repo, "/readme").queryParam("ref", "{sha}").encode()
                .buildAndExpand(Map.of("owner", repo.owner(), "repo", repo.repo(), "sha", headSha)).toUri();
        try {
            JsonNode doc = get(uri).getBody();
            if (!"base64".equals(doc.path("encoding").asText()) || !doc.path("content").isTextual()) {
                throw invalidResponse();
            }
            String text = new String(Base64.getDecoder().decode(doc.path("content").asText()
                    .replace("\n", "").replace("\r", "")), StandardCharsets.UTF_8);
            String[] path = requiredText(doc, "path").split("/", -1);
            var url = publicUrl(repo).pathSegment("blob", headSha);
            for (String segment : path) {
                if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                    throw invalidResponse();
                }
                url.pathSegment(segment);
            }
            return Optional.of(new ReadmeDocument(text, url.build().encode().toUriString()));
        } catch (GitHubException error) {
            if (error.httpStatus() == 404) {
                return Optional.empty();
            }
            throw error;
        } catch (IllegalArgumentException error) {
            throw invalidResponse();
        }
    }

    public ReadmeDocument readSource(RepositoryCoordinates repo, String headSha, String path) {
        requireSha(headSha);
        var api = apiUrl(repo, "/contents");
        var parameters = new java.util.HashMap<String, String>();
        parameters.put("owner", repo.owner());
        parameters.put("repo", repo.repo());
        var link = publicUrl(repo).pathSegment("blob", headSha);
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw invalidResponse();
            }
            String key = "p" + parameters.size();
            parameters.put(key, segment);
            api.pathSegment("{" + key + "}");
            link.pathSegment(segment);
        }
        var uri = api.queryParam("ref", headSha).encode().buildAndExpand(parameters).toUri();
        var file = get(uri).getBody();
        if (!"file".equals(file.path("type").asText()) || !"base64".equals(file.path("encoding").asText())
                || !path.equals(file.path("path").asText()) || !file.path("content").isTextual()) {
            throw invalidResponse();
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(file.get("content").asText().replace("\n", "").replace("\r", ""));
            var text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (text.indexOf('\0') >= 0) throw invalidResponse();
            return new ReadmeDocument(text, link.build().encode().toUriString());
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException error) {
            throw invalidResponse();
        }
    }

    public ReadmeDocument readCommit(RepositoryCoordinates repo, String commit) {
        requireSha(commit);
        var detail = get(endpoint(repo, "/commits/" + commit, Map.of())).getBody();
        if (!commit.equals(sha(detail)) || !detail.path("commit").path("message").isTextual()) throw invalidResponse();
        var stats = detail.path("stats");
        String text = detail.path("commit").get("message").asText() + "\n+" + count(stats, "additions")
                + " / -" + count(stats, "deletions");
        return new ReadmeDocument(text, publicUrl(repo).pathSegment("commit", commit).build().toUriString());
    }

    public List<ReadmeDocument> readPullRequests(RepositoryCoordinates repo, String commit) {
        requireSha(commit);
        var result = new ArrayList<ReadmeDocument>();
        for (var pr : array(get(endpoint(repo, "/commits/" + commit + "/pulls", Map.of())).getBody())) {
            int number = count(pr, "number");
            if (number < 1) throw invalidResponse();
            result.add(discussion(repo, pr, "pull", number));
            if (result.size() == 5) break;
        }
        return List.copyOf(result);
    }

    public ReadmeDocument readIssue(RepositoryCoordinates repo, int number) {
        if (number < 1) throw new IllegalArgumentException("需要有效的问题编号");
        var issue = get(endpoint(repo, "/issues/" + number, Map.of())).getBody();
        if (number != count(issue, "number") || issue.hasNonNull("pull_request")) throw invalidResponse();
        return discussion(repo, issue, "issues", number);
    }

    private ReadmeDocument discussion(RepositoryCoordinates repo, JsonNode item, String type, int number) {
        String body = optionalText(item, "body");
        String title = "#" + number + " " + requiredText(item, "title") + " (" + requiredText(item, "state") + ")";
        return new ReadmeDocument(body == null ? title : title + "\n" + body,
                publicUrl(repo).pathSegment(type, Integer.toString(number)).build().toUriString());
    }

    public List<WorkflowRun> readActions(RepositoryCoordinates repo, String commit) {
        requireSha(commit);
        var uri = apiUrl(repo, "/actions/runs").queryParam("head_sha", commit).queryParam("per_page", 10)
                .buildAndExpand(repo.owner(), repo.repo()).encode().toUri();
        var runs = new ArrayList<WorkflowRun>();
        for (var run : array(get(uri).getBody().path("workflow_runs"))) {
            if (!commit.equals(requiredText(run, "head_sha")) || !run.path("id").isIntegralNumber()
                    || !run.path("id").canConvertToLong() || run.path("id").asLong() <= 0) throw invalidResponse();
            String status = requiredText(run, "status");
            String conclusion = optionalText(run, "conclusion");
            String url = publicUrl(repo).pathSegment("actions", "runs", run.path("id").asText()).build().toUriString();
            runs.add(new WorkflowRun(requiredText(run, "name"), status, conclusion, url));
        }
        return List.copyOf(runs);
    }

    public record WorkflowRun(String name, String status, String conclusion, String url) {
    }

    private void requireSha(String sha) {
        if (!SHA.matcher(sha).matches()) throw new IllegalArgumentException("读取证据需要固定提交 SHA");
    }

    private ResponseEntity<JsonNode> get(URI uri) {
        if (Thread.currentThread().isInterrupted()) {
            throw new GitHubException("GITHUB_TIMEOUT", 504, "GitHub 读取已超时");
        }
        try {
            var result = rest.get().uri(uri).retrieve()
                    .onStatus(status -> status.is3xxRedirection(), (request, response) -> {
                        throw new GitHubException("GITHUB_REPOSITORY_MOVED", 409, "仓库地址已变化，请核对新地址后重新登记");
                    }).toEntity(JsonNode.class);
            if (!result.getStatusCode().is2xxSuccessful() || result.getBody() == null) {
                throw invalidResponse();
            }
            return result;
        } catch (ResourceAccessException error) {
            if (Thread.currentThread().isInterrupted()
                    || error.getMostSpecificCause() instanceof java.net.SocketTimeoutException
                    || error.getMostSpecificCause() instanceof java.net.http.HttpTimeoutException) {
                throw new GitHubException("GITHUB_TIMEOUT", 504, "GitHub 连接或读取超时");
            }
            throw new GitHubException("GITHUB_TRANSPORT", 502, "无法连接到 GitHub");
        } catch (RestClientResponseException error) {
            throw errorResponse(error.getStatusCode().value(), error.getResponseHeaders());
        } catch (RestClientException error) {
            throw invalidResponse();
        }
    }

    private GitHubException errorResponse(int status, HttpHeaders headers) {
        String retryAfter = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        String remaining = headers == null ? null : headers.getFirst("X-RateLimit-Remaining");
        if (status == 429 || (status == 403 && ("0".equals(remaining) || retryAfter != null))) {
            Integer wait = seconds(retryAfter);
            String reset = headers == null ? null : headers.getFirst("X-RateLimit-Reset");
            if (wait == null && reset != null && reset.matches("[0-9]{1,11}")) {
                long delay = Long.parseLong(reset) - Instant.now().getEpochSecond();
                if (delay > 0 && delay <= Integer.MAX_VALUE) wait = (int) delay;
            }
            String message = wait == null ? "GitHub 达到速率限制，请稍后重试"
                    : "GitHub 达到速率限制，请在 " + wait + " 秒后重试";
            return new GitHubException("GITHUB_RATE_LIMITED", 429, message, wait);
        }
        return switch (status) {
            case 403, 401 -> new GitHubException("GITHUB_FORBIDDEN", 403, "GitHub 拒绝读取该资源");
            case 404 -> new GitHubException("GITHUB_NOT_FOUND", 404, "GitHub 资源不存在或不可访问");
            case 409 -> new GitHubException("GITHUB_EMPTY_REPOSITORY", 409, "该仓库暂无可比较的提交，请先推送提交");
            case 408, 504 -> new GitHubException("GITHUB_TIMEOUT", 504, "GitHub 响应超时");
            default -> new GitHubException("GITHUB_UPSTREAM", 502, "GitHub 返回上游错误");
        };
    }

    private Integer seconds(String value) {
        if (value == null || !value.matches("[0-9]{1,8}")) {
            return null;
        }
        return Integer.parseInt(value);
    }

    private URI page(RepositoryCoordinates repo, String suffix, Map<String, String> arguments, int page) {
        var variables = new java.util.HashMap<>(arguments);
        variables.put("owner", repo.owner());
        variables.put("repo", repo.repo());
        return apiUrl(repo, suffix).queryParam("per_page", 100).queryParam("page", page)
                .encode().buildAndExpand(variables).toUri();
    }

    private URI endpoint(RepositoryCoordinates repo, String suffix, Map<String, String> arguments) {
        var variables = new java.util.HashMap<>(arguments);
        variables.put("owner", repo.owner());
        variables.put("repo", repo.repo());
        return apiUrl(repo, suffix).encode().buildAndExpand(variables).toUri();
    }

    private UriComponentsBuilder apiUrl(RepositoryCoordinates repository, String suffix) {
        return UriComponentsBuilder.fromUriString(API).path("/repos/{owner}/{repo}" + suffix);
    }

    private UriComponentsBuilder publicUrl(RepositoryCoordinates repo) {
        return UriComponentsBuilder.fromUriString("https://github.com").pathSegment(repo.owner(), repo.repo());
    }

    private boolean hasNext(HttpHeaders headers, PageIdentity identity, int nextNumber) {
        List<String> links = headers.getOrEmpty(HttpHeaders.LINK);
        for (String link : links) {
            var matcher = NEXT.matcher(link);
            if (matcher.find()) {
                try {
                    URI next = URI.create(matcher.group(1));
                    if (!"https".equalsIgnoreCase(next.getScheme()) || !API_HOST.equalsIgnoreCase(next.getHost())
                            || next.getRawUserInfo() != null || next.getRawFragment() != null
                            || (next.getPort() != -1 && next.getPort() != 443)
                            || !validPageQuery(next.getRawQuery(), nextNumber) || !identity.matches(next.getRawPath())) {
                        throw invalidResponse();
                    }
                } catch (IllegalArgumentException error) {
                    throw invalidResponse();
                }
                return true;
            }
        }
        return false;
    }

    private boolean validPageQuery(String query, int page) {
        if (query == null) {
            return false;
        }
        boolean correctPage = false;
        boolean hasSize = false;
        for (String item : query.split("&", -1)) {
            if (item.equals("page=" + page) && !correctPage) {
                correctPage = true;
            } else if (item.equals("per_page=100") && !hasSize) {
                hasSize = true;
            } else {
                return false;
            }
        }
        return correctPage;
    }

    private final class PageIdentity {
        private final RepositoryCoordinates repo;
        private final String firstPath;
        private final String suffix;
        private Long githubId;

        private PageIdentity(RepositoryCoordinates repo, String firstPath, String suffix) {
            this.repo = repo;
            this.firstPath = firstPath;
            this.suffix = suffix;
        }

        boolean matches(String path) {
            if (firstPath.equals(path)) {
                return true;
            }
            if (!path.startsWith("/repositories/") || !path.endsWith(suffix)) {
                return false;
            }
            if (githubId == null) {
                githubId = getRepository(repo).id();
            }
            return path.equals("/repositories/" + githubId + suffix);
        }
    }

    private void addCommits(RepositoryCoordinates repo, JsonNode details, List<GitHubCommit> commits) {
        for (JsonNode commit : array(details.path("commits"))) {
            String sha = sha(commit);
            String url = publicUrl(repo).pathSegment("commit", sha).build().toUriString();
            JsonNode message = commit.path("commit").path("message");
            if (!message.isTextual()) throw invalidResponse();
            commits.add(new GitHubCommit(sha, message.asText(), url));
        }
    }

    private List<GitHubChangedFile> files(JsonNode files) {
        if (files == null || files.isNull()) {
            return null;
        }
        var result = new ArrayList<GitHubChangedFile>();
        for (JsonNode file : array(files)) {
            String patch = optionalText(file, "patch");
            boolean truncated = patch != null && patch.length() > 6_000;
            if (truncated) patch = patch.substring(0, Character.isHighSurrogate(patch.charAt(5999)) ? 5999 : 6000);
            result.add(new GitHubChangedFile(requiredText(file, "filename"), requiredText(file, "status"),
                    count(file, "additions"), count(file, "deletions"), patch, truncated));
        }
        return List.copyOf(result);
    }

    private Instant publishedAt(JsonNode release) {
        String timestamp = optionalText(release, "published_at");
        try {
            return timestamp == null ? null : Instant.parse(timestamp);
        } catch (DateTimeParseException error) {
            throw invalidResponse();
        }
    }

    private JsonNode array(JsonNode node) {
        if (!node.isArray()) {
            throw invalidResponse();
        }
        return node;
    }

    private String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw invalidResponse();
        }
        return value.asText();
    }

    private String requiredText(JsonNode node, String field) {
        String text = optionalText(node, field);
        if (text == null || text.isBlank()) {
            throw invalidResponse();
        }
        return text;
    }

    private boolean flag(JsonNode node, String field) {
        if (!node.path(field).isBoolean()) {
            throw invalidResponse();
        }
        return node.path(field).asBoolean();
    }

    private int count(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw invalidResponse();
        }
        return value.intValue();
    }

    private String sha(JsonNode node) {
        String value = requiredText(node, "sha");
        if (!SHA.matcher(value).matches()) {
            throw invalidResponse();
        }
        return value;
    }

    private GitHubException invalidResponse() {
        return new GitHubException("GITHUB_INVALID_RESPONSE", 502, "GitHub 返回的数据或分页地址不符合约定");
    }

    private GitHubException unavailableRepository() {
        return new GitHubException("REPOSITORY_UNAVAILABLE", 404, "仓库不存在或不能公开访问");
    }
}
