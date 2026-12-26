package com.githubsteward.analysis;

import java.time.Instant;

import com.githubsteward.analysis.AnalysisFacts.BaselineStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "analysis_runs")
public class AnalysisRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private long repositoryId;
    private String defaultBranch;
    private String baseTag;
    private String targetTag;
    private String modelConfig;
    private String baseSha;
    private String headSha;
    @Enumerated(EnumType.STRING)
    private Status status;
    @Enumerated(EnumType.STRING)
    private BaselineStatus baselineStatus;
    private String compareStatus;
    @Column(columnDefinition = "LONGTEXT")
    private String factsJson;
    @Column(columnDefinition = "LONGTEXT")
    private String reportJson;
    private String errorCode;
    private String errorMessage;
    private Instant createdAt;

    protected AnalysisRun() {
    }

    AnalysisRun(long repositoryId, AnalysisFacts facts, Status status, String factsJson, String reportJson,
                String errorCode, String errorMessage, String targetTag, String modelConfig) {
        this.repositoryId = repositoryId;
        this.defaultBranch = facts.defaultBranch();
        this.baseTag = facts.baseTag();
        this.targetTag = targetTag;
        this.modelConfig = modelConfig;
        this.baseSha = facts.baseSha();
        this.headSha = facts.headSha();
        this.baselineStatus = facts.baselineStatus();
        this.compareStatus = facts.comparison() == null ? null : facts.comparison().status();
        this.status = status;
        this.factsJson = factsJson;
        this.reportJson = reportJson;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public long getRepositoryId() { return repositoryId; }
    public String getDefaultBranch() { return defaultBranch; }
    public String getBaseTag() { return baseTag; }
    public String getBaseSha() { return baseSha; }
    public String getHeadSha() { return headSha; }
    public Status getStatus() { return status; }
    public BaselineStatus getBaselineStatus() { return baselineStatus; }
    public String getCompareStatus() { return compareStatus; }
    String getFactsJson() { return factsJson; }
    String getReportJson() { return reportJson; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }

    public enum Status {
        COMPLETED, NO_BASELINE, FACTS_ONLY, FAILED
    }
}
