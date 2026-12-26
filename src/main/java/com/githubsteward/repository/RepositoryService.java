package com.githubsteward.repository;

import java.util.List;
import com.githubsteward.account.Owner;
import com.githubsteward.github.GitHubRepository;

import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.RepositoryCoordinates;
import com.githubsteward.github.RepositoryInputParser;
import com.githubsteward.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class RepositoryService {
    @org.springframework.beans.factory.annotation.Value("${steward.multi-user:true}")
    private boolean multi;

    private long owner() { return multi ? Owner.id() : 0; }

    private final GitHubClient client;
    private final RepositoryStore store;

    public RepositoryService(GitHubClient client, RepositoryStore store) {
        this.client = client;
        this.store = store;
    }

    public RegisteredRepository register(String input) {
        var repository = client.getRepository(RepositoryInputParser.parse(input));
        store.register(owner(), repository.id(), repository.fullName(), repository.defaultBranch());
        return store.findByOwnerIdAndGithubRepoId(owner(), repository.id()).orElseThrow();
    }

    public List<RegisteredRepository> list() {
        return store.findByOwnerIdOrderByIdAsc(owner());
    }

    public RegisteredRepository require(long id) {
        return store.findByIdAndOwnerId(id, owner()).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND", "仓库未登记"));
    }

    public GitHubRepository verify(RegisteredRepository repository) {
        var current = client.getRepository(coordinates(repository));
        if (current.id() != repository.getGithubRepoId()) {
            throw new ApiException(HttpStatus.CONFLICT, "REPOSITORY_CHANGED", "仓库身份已变化，请重新登记");
        }
        if (!current.defaultBranch().equals(repository.getDefaultBranch()) || !current.fullName().equals(repository.getFullName())) {
            store.register(repository.ownerId(), current.id(), current.fullName(), current.defaultBranch());
        }
        return current;
    }

    public RepositoryCoordinates coordinates(RegisteredRepository repository) {
        return RepositoryInputParser.parse(repository.getFullName());
    }
}
