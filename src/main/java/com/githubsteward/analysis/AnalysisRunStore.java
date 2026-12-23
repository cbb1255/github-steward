package com.githubsteward.analysis;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalysisRunStore extends JpaRepository<AnalysisRun, Long> {
    List<AnalysisRun> findAllByRepositoryIdOrderByCreatedAtDescIdDesc(long repositoryId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select run from AnalysisRun run where run.id = :id")
    Optional<AnalysisRun> lock(@Param("id") long id);
}
