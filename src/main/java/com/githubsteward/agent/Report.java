package com.githubsteward.agent;

import java.util.List;

public record Report(List<ConfirmedChange> confirmedChanges, List<Unknown> unknowns,
                     List<Suggestion> suggestions, List<Evidence> evidence, List<ToolTrace> toolTrace) {
    public record ConfirmedChange(String text, List<String> evidenceIds) {
    }

    public record Unknown(String text) {
    }

    public record Suggestion(String id, String text, List<String> evidenceIds) {
    }

    public record Evidence(String id, String type, String url, String ref, String summary) {
    }

    public record ToolTrace(String tool, String ref, String outcome, String evidenceId) {
    }
}
