package com.githubsteward.repository;

import java.util.List;

import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.github.RepositoryInputParser;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RepositoryService {
    private final GitHubClient client;
    private final RepositoryStore store;

    public RepositoryService(GitHubClient client, RepositoryStore store) {
        this.client = client;
        this.store = store;
    }

    public RegisteredRepository register(String input) {
        var repository = client.getRepository(RepositoryInputParser.parse(input));
        store.register(repository.id(), repository.fullName(), repository.defaultBranch());
        return store.findByGithubRepoId(repository.id()).orElseThrow();
    }

    public List<RegisteredRepository> list() {
        return store.findAllByOrderByIdAsc();
    }

    public RegisteredRepository require(long id) {
        return store.findById(id).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND", "仓库未登记"));
    }

    public RepositoryCoordinates coordinates(RegisteredRepository repository) {
        return RepositoryInputParser.parse(repository.getFullName());
    }
}
