package com.githubsteward.agent;

import java.time.Instant;
import java.util.List;

public record Report(List<ConfirmedChange> confirmedChanges, List<Unknown> unknowns,
                     List<Suggestion> suggestions, List<Evidence> evidence, List<ToolTrace> toolTrace,
                     String targetTag, List<String> risks, String modelConfig, ModelUsage modelUsage,
                     Integer modelCommits, Integer modelFiles) {
    public record ConfirmedChange(String text, List<String> evidenceIds, String type, String quote) {
        public ConfirmedChange(String text, List<String> evidenceIds) {
            this(text, evidenceIds, "COMPARE", null);
        }
    }

    public record Unknown(String text) {
    }

    public record Suggestion(String id, String text, List<String> evidenceIds) {
    }

    public record Evidence(String id, String type, String url, String ref, String summary,
                           Instant capturedAt, Boolean truncated) {
    }

    public record ModelUsage(int calls, int retries, long durationMillis, Long inputTokens, Long outputTokens,
                             List<ModelCall> rounds) {
    }

    public record ModelCall(int attempt, long durationMillis, Integer inputTokens, Integer outputTokens) {
    }

    public record ToolTrace(String tool, String ref, String outcome, String evidenceId) {
    }
}
