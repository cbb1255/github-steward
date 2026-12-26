package com.githubsteward.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface RepositoryStore extends JpaRepository<RegisteredRepository, Long> {
    Optional<RegisteredRepository> findByOwnerIdAndGithubRepoId(long ownerId, long githubRepoId);

    Optional<RegisteredRepository> findByIdAndOwnerId(long id, long ownerId);

    List<RegisteredRepository> findByOwnerIdOrderByIdAsc(long ownerId);

    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO repositories (owner_id, github_repo_id, full_name, default_branch, created_at)
            VALUES (:owner, :githubId, :fullName, :branch, CURRENT_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE full_name = :fullName, default_branch = :branch
            """, nativeQuery = true)
    void register(@Param("owner") long owner, @Param("githubId") long githubId, @Param("fullName") String fullName,
                  @Param("branch") String branch);
}
