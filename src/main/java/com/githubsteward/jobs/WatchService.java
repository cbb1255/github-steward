package com.githubsteward.jobs;

import com.githubsteward.account.Owner;
import com.githubsteward.github.GitHubClient;
import com.githubsteward.github.RepositoryInputParser;
import com.githubsteward.repository.RepositoryService;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;

@RestController
@EnableScheduling
@RequestMapping("/api/repositories/{id}/watch")
public class WatchService {
    private final JdbcTemplate db;
    private final RepositoryService repositories;
    private final GitHubClient github;
    private final boolean multi;

    public WatchService(JdbcTemplate db, RepositoryService repositories, GitHubClient github,
                        @Value("${steward.multi-user:true}") boolean multi) {
        this.db = db;
        this.repositories = repositories;
        this.github = github;
        this.multi = multi;
    }

    record Watch(boolean enabled, boolean updateAvailable, String headSha, String seenSha) {}
    record Subscription(long repositoryId, long ownerId) {}

    @GetMapping
    Watch state(@PathVariable long id) {
        repositories.require(id);
        return db.query("SELECT seen_sha,observed_sha FROM repository_watch WHERE repository_id=?",
                (rs, i) -> new Watch(true, !rs.getString(1).equals(rs.getString(2)), rs.getString(2), rs.getString(1)), id)
                .stream().findFirst().orElse(new Watch(false, false, null, null));
    }

    @PostMapping
    Watch update(@PathVariable long id, @RequestBody Map<String,Boolean> request) {
        repositories.require(id);
        if (request.get("enabled") == null) throw new IllegalArgumentException("enabled");
        if (request.get("enabled")) {
            String head = currentHead(id);
            db.update("""
                    INSERT INTO repository_watch(repository_id,seen_sha,observed_sha) VALUES(?,?,?)
                    ON DUPLICATE KEY UPDATE observed_sha=?
                    """, id,head,head,head);
        } else {
            db.update("DELETE FROM repository_watch WHERE repository_id=?", id);
        }
        return state(id);
    }

    private String currentHead(long id) {
        var meta = repositories.verify(repositories.require(id));
        return github.resolveCommit(RepositoryInputParser.parse(meta.fullName()), "refs/heads/" + meta.defaultBranch());
    }

    void acknowledge(long id, String sha) {
        // Manual checks can finish before the next scheduled poll. Keep a newer pending observation.
        db.update("""
                UPDATE repository_watch SET observed_sha=CASE WHEN seen_sha=observed_sha THEN ? ELSE observed_sha END,
                    seen_sha=? WHERE repository_id=?
                """, sha, sha, id);
    }

    @Scheduled(fixedDelayString = "${steward.watch-interval:PT1H}", initialDelayString = "${steward.watch-interval:PT1H}")
    public void check() {
        var watches = db.query("""
                SELECT r.id, r.owner_id FROM repository_watch w JOIN repositories r ON r.id=w.repository_id
                LEFT JOIN steward_accounts a ON a.id=r.owner_id
                WHERE (r.owner_id=0 AND ?=FALSE) OR (a.enabled=TRUE AND ?=TRUE)
                """, (rs,i) -> new Subscription(rs.getLong(1),rs.getLong(2)), multi,multi);
        for (var watch : watches) {
            try {
                Owner.run(watch.ownerId(), () -> db.update(
                        "UPDATE repository_watch SET observed_sha=? WHERE repository_id=?",
                        currentHead(watch.repositoryId()), watch.repositoryId()));
            } catch (RuntimeException error) {
                LoggerFactory.getLogger(WatchService.class).warn("Cannot check repository {}", watch.repositoryId(), error);
            }
        }
    }
}
