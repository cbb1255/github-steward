package com.githubsteward.web;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.githubsteward.analysis.AnalysisHistoryService;
import com.githubsteward.analysis.AnalysisHistoryService.RunDetail;
import com.githubsteward.analysis.AnalysisHistoryService.RunSummary;
import com.githubsteward.analysis.ReleaseAnalysisService;
import com.githubsteward.analysis.ReleaseService;
import com.githubsteward.analysis.ReleaseService.ReleaseOptions;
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
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class StewardController {
    private final RepositoryService repositories;
    private final ReleaseService releases;
    private final ReleaseAnalysisService analyses;
    private final AnalysisHistoryService history;
    private final TodoService todos;

    public StewardController(RepositoryService repositories, ReleaseService releases, ReleaseAnalysisService analyses,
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
    public ReleaseOptions listReleases(@PathVariable long id) {
        return releases.listOptions(repositories.coordinates(repositories.require(id)));
    }

    @PostMapping("/repositories/{id}/analyses")
    public ResponseEntity<?> analyze(@PathVariable long id, @RequestBody(required = false) JsonNode request) {
        var result = analyses.generateReport(id, baselineTag(request));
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
    public List<RunSummary> listAnalyses(@PathVariable long id) {
        return history.list(id);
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

    private String baselineTag(JsonNode request) {
        if (request == null) {
            return null;
        }
        if (!request.isObject()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ANALYSIS_REQUEST", "分析请求应是 JSON 对象");
        }
        JsonNode tag = request.get("baselineTag");
        if (tag == null) {
            return null;
        }
        if (!tag.isTextual() || tag.asText().length() > 512 || tag.asText().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_BASELINE_TAG", "基线标签须为非空字符串");
        }
        return tag.asText();
    }

    public record RegisterRequest(@NotBlank @Size(max = 512) String input) {}
    public record SaveTodosRequest(@NotEmpty @Size(max = 16) List<@NotBlank @Size(max = 32) String> suggestionIds) {}
    public record ApiError(String code, String message, Long runId) {}
}
