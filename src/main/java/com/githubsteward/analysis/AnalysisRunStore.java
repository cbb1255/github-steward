package com.githubsteward.analysis;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalysisRunStore extends JpaRepository<AnalysisRun, Long> {
    @Query("""
            select new com.githubsteward.analysis.AnalysisHistoryService$RunSummary(
                r.id, r.repositoryId, r.createdAt, r.status, r.baselineStatus, r.baseTag,
                r.baseSha, r.headSha, r.compareStatus, r.errorCode)
            from AnalysisRun r
            where r.repositoryId = :repo and (:before is null or exists (
                select c.id from AnalysisRun c where c.repositoryId = :repo and c.id = :before
                  and (r.createdAt < c.createdAt or (r.createdAt = c.createdAt and r.id < c.id))))
            order by r.createdAt desc, r.id desc
            """)
    List<AnalysisHistoryService.RunSummary> summaries(@Param("repo") long repositoryId,
                                                       @Param("before") Long before, Pageable page);

    @Query("""
            select r from AnalysisRun r where r.repositoryId = :repo
              and (r.baseTag = :tag or (r.baseTag is null and :tag is null))
              and (r.baseSha = :base or (r.baseSha is null and :base is null))
              and r.headSha = :head and r.defaultBranch = :branch
              and (r.targetTag = :target or (r.targetTag is null and :target is null))
              and r.modelConfig = :model
              and (r.status in (COMPLETED, NO_BASELINE)
                or (r.status = FACTS_ONLY and r.errorCode = 'MODEL_NOT_CONFIGURED'))
            order by r.createdAt desc, r.id desc
            """)
    List<AnalysisRun> reusable(@Param("repo") long repositoryId, @Param("tag") String tag,
                              @Param("base") String base, @Param("head") String head,
                              @Param("branch") String branch, @Param("target") String target,
                              @Param("model") String model, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select run from AnalysisRun run where run.id = :id")
    Optional<AnalysisRun> lock(@Param("id") long id);
}
