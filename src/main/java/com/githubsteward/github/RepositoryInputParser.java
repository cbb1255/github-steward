package com.githubsteward.github;

import java.net.URI;
import java.util.regex.Pattern;

public final class RepositoryInputParser {
    private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9-]+");
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9._-]+");

    private RepositoryInputParser() {
    }

    public static RepositoryCoordinates parse(String input) {
        if (input == null || input.isBlank()) {
            throw invalid();
        }
        String path = input.strip();
        if (path.contains("://")) {
            URI uri = URI.create(path);
            String authority = uri.getRawAuthority();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || (!"github.com".equalsIgnoreCase(authority) && !"github.com:443".equalsIgnoreCase(authority))
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw invalid();
            }
            path = uri.getRawPath();
            if (!path.startsWith("/")) {
                throw invalid();
            }
            path = path.substring(1);
        }
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        String[] parts = path.split("/", -1);
        if (parts.length != 2 || !OWNER.matcher(parts[0]).matches()) {
            throw invalid();
        }
        String repo = parts[1];
        if (repo.endsWith(".git")) {
            repo = repo.substring(0, repo.length() - 4);
        }
        if (!REPOSITORY.matcher(repo).matches() || repo.equals(".") || repo.equals("..")) {
            throw invalid();
        }
        return new RepositoryCoordinates(parts[0], repo);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请输入 GitHub 仓库首页或 owner/repo");
    }
}
