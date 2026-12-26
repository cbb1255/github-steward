package com.githubsteward.analysis;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.GitHubRelease;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ReleaseService {
    private final GitHubClient client;

    public ReleaseService(GitHubClient client) {
        this.client = client;
    }

    public ReleaseOptions listOptions(RepositoryCoordinates repository) {
        List<ReleaseOption> releases = published(repository).stream()
                .map(release -> new ReleaseOption(release.tagName(), release.publishedAt(),
                        release.prerelease(), release.url()))
                .toList();
        return new ReleaseOptions(releases, releases.isEmpty() ? null : releases.getFirst().tag());
    }

    public List<GitHubRelease> published(RepositoryCoordinates repository) {
        return client.listReleases(repository).stream()
                .filter(release -> !release.draft() && release.publishedAt() != null)
                .sorted(Comparator.comparing(GitHubRelease::publishedAt).reversed()
                        .thenComparing(GitHubRelease::tagName))
                .toList();
    }

    public Optional<GitHubRelease> selectBaseline(List<GitHubRelease> releases, String baselineTag) {
        if (baselineTag == null) {
            return releases.stream().findFirst();
        }
        var release = releases.stream().filter(item -> item.tagName().equals(baselineTag)).findFirst();
        if (release.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BASELINE_NOT_RELEASED", "指定标签不在可选发布中");
        }
        return release;
    }

    public record ReleaseOptions(List<ReleaseOption> releases, String defaultTag) {
    }

    public record ReleaseOption(String tag, Instant publishedAt, boolean prerelease, String url) {
    }
}
