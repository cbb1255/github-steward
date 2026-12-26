package com.githubsteward.web;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.githubsteward.analysis.AnalysisHistoryService;
import com.githubsteward.analysis.AnalysisHistoryService.RunDetail;
import com.githubsteward.analysis.AnalysisHistoryService.RunSummary;
import com.githubsteward.analysis.ReleaseService;
import com.githubsteward.analysis.ReleaseService.ReleaseOption;
import com.githubsteward.github.RepositoryInputParser;
import com.githubsteward.jobs.AnalysisJobs;
import com.githubsteward.repository.RegisteredRepository;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.todo.Todo;
import com.githubsteward.todo.TodoService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class StewardController {
    private final RepositoryService repositories;
    private final ReleaseService releases;
    private final AnalysisJobs analyses;
    private final AnalysisHistoryService history;
    private final TodoService todos;

    public StewardController(RepositoryService repositories, ReleaseService releases, AnalysisJobs analyses,
                             AnalysisHistoryService history, TodoService todos) {
        this.repositories = repositories;
        this.releases = releases;
        this.analyses = analyses;
        this.history = history;
        this.todos = todos;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @PostMapping("/repositories")
    public RegisteredRepository register(@Valid @RequestBody RegisterRequest request) {
        return repositories.register(request.input());
    }

    @GetMapping("/repositories")
    public List<RegisteredRepository> listRepositories() {
        return repositories.list();
    }

    @GetMapping("/repositories/{id}/releases")
    public ReleaseList listReleases(@PathVariable long id) {
        var repo = repositories.verify(repositories.require(id));
        var options = releases.listOptions(RepositoryInputParser.parse(repo.fullName()));
        return new ReleaseList(options.releases(), options.defaultTag(), repo.fullName(), repo.defaultBranch());
    }

    @PostMapping("/repositories/{id}/analyses")
    public ResponseEntity<?> analyze(@PathVariable long id, @RequestBody(required = false) JsonNode request) {
        var result = analyses.generate(id, tag(request, "baselineTag"), tag(request, "targetTag"));
        if (result.httpStatus() == 200) {
            return ResponseEntity.ok(result.detail());
        }
        var response = ResponseEntity.status(result.httpStatus());
        if (result.retryAfterSeconds() != null) {
            response.header("Retry-After", result.retryAfterSeconds().toString());
        }
        var detail = result.detail();
        return response.body(new ApiError(detail.errorCode(), detail.errorMessage(), detail.id()));
    }

    @GetMapping("/repositories/{id}/analyses")
    public List<RunSummary> listAnalyses(@PathVariable long id, @RequestParam(required = false) Long before,
                                          @RequestParam(defaultValue = "25") int limit) {
        return history.list(id, before, limit);
    }

    @GetMapping("/analyses/{runId}")
    public RunDetail getAnalysis(@PathVariable long runId) {
        return history.get(runId);
    }

    @PostMapping("/analyses/{runId}/todos")
    public List<Todo> saveTodos(@PathVariable long runId, @Valid @RequestBody SaveTodosRequest request) {
        return todos.saveSelected(runId, request.suggestionIds());
    }

    @GetMapping("/analyses/{runId}/todos")
    public List<Todo> listTodos(@PathVariable long runId) {
        return todos.list(runId);
    }

    private String tag(JsonNode request, String key) {
        if (request == null) {
            return null;
        }
        if (!request.isObject()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ANALYSIS_REQUEST", "分析请求应是 JSON 对象");
        }
        JsonNode tag = request.get(key);
        if (tag == null) {
            return null;
        }
        if (!tag.isTextual() || tag.asText().length() > 512 || tag.asText().isBlank()) {
            String code = key.equals("baselineTag") ? "INVALID_BASELINE_TAG" : "INVALID_TARGET_TAG";
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "发布标签须为不超过 512 个字符的非空字符串");
        }
        return tag.asText();
    }

    public record RegisterRequest(@NotBlank @Size(max = 512) String input) {}
    public record ReleaseList(List<ReleaseOption> releases, String defaultTag, String fullName, String defaultBranch) {}
    public record SaveTodosRequest(@NotEmpty @Size(max = 16) List<@NotBlank @Size(max = 32) String> suggestionIds) {}
    public record ApiError(String code, String message, Long runId) {}
}
