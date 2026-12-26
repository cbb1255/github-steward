package com.githubsteward.todo;

import com.githubsteward.analysis.AnalysisHistoryService;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/analyses/{runId}/todos/{id}")
public class TodoController {
    private final AnalysisHistoryService history;
    private final RepositoryService repositories;
    private final TodoService todos;
    private final IssueGateway issues;

    public TodoController(AnalysisHistoryService history, RepositoryService repositories,
                          TodoService todos, IssueGateway issues) {
        this.history = history;
        this.repositories = repositories;
        this.todos = todos;
        this.issues = issues;
    }

    @PostMapping("/status")
    public Todo status(@PathVariable long runId, @PathVariable long id, @RequestBody Status request) {
        return todos.changeStatus(runId, id, request.status());
    }

    @GetMapping("/issue")
    public Preview preview(@PathVariable long runId, @PathVariable long id) {
        var run = history.get(runId);
        var todo = todos.require(runId, id);
        var repo = repositories.require(run.repositoryId());
        String text = todo.getText();
        String title = text.lines().filter(line -> !line.isBlank()).findFirst().orElseThrow();
        if (title.codePointCount(0, title.length()) > 120) {
            title = title.substring(0, title.offsetByCodePoints(0, 119)) + "…";
        }
        String body = text + "\n\n目标提交 " + run.headSha();
        if (run.baseSha() != null) body += "\n基线提交 " + run.baseSha();
        return new Preview(repo.getFullName(), title, body);
    }

    @PostMapping("/issue")
    public Todo create(@PathVariable long runId, @PathVariable long id, @Valid @RequestBody Publish request) {
        var draft = preview(runId, id);
        if (!request.confirmed() || !draft.equals(request.preview()) || request.token().chars().anyMatch(c -> c <= 32 || c > 126)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PREVIEW", "请核对仓库和令牌，并确认当前 Issue 预览");
        }
        String repo = verifyRepository(runId);
        if (!draft.repository().equals(repo)) {
            throw new ApiException(HttpStatus.CONFLICT, "ISSUE_DESTINATION_CHANGED", "仓库名称已变化，请重新预览");
        }
        todos.track(runId, id, null, null, "PUBLISHING");
        IssueGateway.Issue issue;
        try {
            issue = issues.create(repo, draft.title(), draft.body(), request.token());
        } catch (ApiException error) {
            String state = error.code().equals("ISSUE_REJECTED") ? null : "CHECK_REQUIRED";
            todos.track(runId, id, "PUBLISHING", null, state);
            throw error;
        }
        return todos.track(runId, id, "PUBLISHING", issue.number(), issue.state());
    }

    @PostMapping("/issue/link")
    public Todo link(@PathVariable long runId, @PathVariable long id, @Valid @RequestBody Link request) {
        String repo = verifyRepository(runId);
        Todo todo = todos.require(runId, id);
        var issue = issues.read(repo, request.number());
        return todos.track(runId, id, todo.getIssueState(), issue.number(), issue.state());
    }

    private String verifyRepository(long runId) {
        var run = history.get(runId);
        return repositories.verify(repositories.require(run.repositoryId())).fullName();
    }

    public record Status(String status) {}
    public record Preview(String repository, String title, String body) {}
    public record Publish(boolean confirmed, @NotNull Preview preview, @NotBlank @Size(max = 1024) String token) {}
    public record Link(@Positive long number) {}
}
