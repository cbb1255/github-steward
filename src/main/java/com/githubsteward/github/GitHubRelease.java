package com.githubsteward.github;

import java.time.Instant;

public record GitHubRelease(String tagName, boolean draft, boolean prerelease, Instant publishedAt,
                            String url, String body) {
}
