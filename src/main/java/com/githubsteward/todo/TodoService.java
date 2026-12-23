package com.githubsteward.todo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.githubsteward.agent.Report.Suggestion;
import com.githubsteward.analysis.AnalysisHistoryService;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TodoService {
    private final AnalysisHistoryService history;
    private final TodoStore store;

    public TodoService(AnalysisHistoryService history, TodoStore store) {
        this.history = history;
        this.store = store;
    }

    @Transactional
    public List<Todo> saveSelected(long runId, List<String> suggestionIds) {
        var run = history.lockForTodo(runId);
        var selected = new LinkedHashSet<>(suggestionIds);
        if (run.report() == null || selected.isEmpty()) {
            throw invalid();
        }
        var suggestions = run.report().suggestions().stream()
                .collect(Collectors.toMap(Suggestion::id, Function.identity()));
        if (!suggestions.keySet().containsAll(selected)) {
            throw invalid();
        }
        var saved = new LinkedHashMap<String, Todo>();
        store.findAllByRunIdOrderByIdAsc(runId).forEach(todo -> saved.put(todo.getSuggestionId(), todo));
        var result = new ArrayList<Todo>();
        for (String id : selected) {
            Todo todo = saved.get(id);
            if (todo == null) {
                todo = store.save(new Todo(runId, id, suggestions.get(id).text()));
            }
            result.add(todo);
        }
        return List.copyOf(result);
    }

    public List<Todo> list(long runId) {
        history.get(runId);
        return store.findAllByRunIdOrderByIdAsc(runId);
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SUGGESTIONS", "只能保存本报告中已选的建议");
    }
}
