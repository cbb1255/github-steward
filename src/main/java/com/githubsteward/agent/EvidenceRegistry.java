package com.githubsteward.agent;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.githubsteward.agent.Report.Evidence;

public final class EvidenceRegistry {
    private final Map<String, Evidence> evidence = new LinkedHashMap<>();

    public Evidence record(String type, String url, String ref, String summary) {
        return record(type, url, ref, summary, false);
    }

    public synchronized Evidence record(String type, String url, String ref, String summary, boolean truncated) {
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !"github.com".equalsIgnoreCase(uri.getHost())
                || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new IllegalArgumentException("证据须来自 GitHub HTTPS 链接");
        }
        for (var item : evidence.values()) {
            if (item.type().equals(type) && item.url().equals(url) && item.ref().equals(ref)) {
                return item;
            }
        }
        var item = new Evidence("E" + (evidence.size() + 1), type, url, ref, summary, Instant.now(), truncated);
        evidence.put(item.id(), item);
        return item;
    }

    public synchronized Optional<Evidence> find(String evidenceId) {
        return Optional.ofNullable(evidence.get(evidenceId));
    }

    public synchronized List<Evidence> snapshot() {
        return List.copyOf(evidence.values());
    }
}
