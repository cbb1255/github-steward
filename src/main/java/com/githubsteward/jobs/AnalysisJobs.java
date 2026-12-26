package com.githubsteward.jobs;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import com.githubsteward.account.Owner;
import com.githubsteward.analysis.AnalysisHistoryService.RunDetail;
import com.githubsteward.analysis.ReleaseAnalysisService;
import com.githubsteward.analysis.ReleaseAnalysisService.RequestedRun;
import com.githubsteward.repository.RepositoryService;
import com.githubsteward.web.ApiException;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/repositories/{id}/jobs")
public class AnalysisJobs {
    private final RepositoryService repositories;
    private final ReleaseAnalysisService analyses;
    private final WatchService watches;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<Long, Job> latest = new ConcurrentHashMap<>();

    public AnalysisJobs(RepositoryService repositories, ReleaseAnalysisService analyses, WatchService watches) {
        this.repositories = repositories;
        this.analyses = analyses;
        this.watches = watches;
    }

    record Request(@Size(max=512) @Pattern(regexp=".*\\S.*") String baselineTag,
                   @Size(max=512) @Pattern(regexp=".*\\S.*") String targetTag, boolean refresh) {}
    record Job(String id, Request request, CompletableFuture<RequestedRun> result) {}
    record View(String id, String status, Long runId, String errorMessage, boolean reused, RunDetail detail) {}

    @GetMapping
    ResponseEntity<View> latest(@PathVariable long id) {
        repositories.require(id);
        var job = latest.get(id);
        return job == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view(job));
    }

    @PostMapping
    View start(@PathVariable long id, @Valid @RequestBody Request request) {
        return view(submit(id, request));
    }

    public RequestedRun generate(long id, String baselineTag, String targetTag) {
        try {
            return submit(id, new Request(baselineTag, targetTag, true)).result().join();
        } catch (CompletionException error) {
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            throw error;
        }
    }

    private Job submit(long id, Request request) {
        repositories.require(id);
        long owner = Owner.id();
        return latest.compute(id, (key, current) -> {
            if (current != null && !current.result().isDone()) {
                if (!current.request().equals(request)) {
                    throw new ApiException(HttpStatus.CONFLICT, "ANALYSIS_BUSY", "此仓库正在分析另一组版本");
                }
                return current;
            }
            var result = new CompletableFuture<RequestedRun>();
            workers.submit(() -> Owner.run(owner, () -> {
                try {
                    var response = analyses.generateReport(id, request.baselineTag(), request.targetTag(), !request.refresh());
                    if (response.httpStatus() == 200 && request.targetTag() == null) {
                        watches.acknowledge(id, response.detail().headSha());
                    }
                    result.complete(response);
                } catch (RuntimeException error) {
                    LoggerFactory.getLogger(AnalysisJobs.class).error("Analysis failed for repository {}", id, error);
                    result.completeExceptionally(error);
                }
            }));
            return new Job(UUID.randomUUID().toString(), request, result);
        });
    }

    private View view(Job job) {
        if (!job.result().isDone()) return new View(job.id(), "RUNNING", null, null, false, null);
        if (job.result().isCompletedExceptionally()) {
            return new View(job.id(), "FAILED", null, "分析任务异常，请核对历史记录后重试", false, null);
        }
        var result = job.result().join();
        var detail = result.detail();
        return new View(job.id(), result.httpStatus() == 200 ? "DONE" : "FAILED", detail.id(),
                detail.errorMessage(), result.reused(), detail);
    }

    @PreDestroy
    void stop() { workers.shutdownNow(); }
}
