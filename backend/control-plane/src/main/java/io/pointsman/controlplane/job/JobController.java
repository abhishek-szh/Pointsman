package io.pointsman.controlplane.job;

import io.pointsman.common.job.JobStore;
import io.pointsman.controlplane.job.JobDtos.JobFilter;
import io.pointsman.controlplane.job.JobDtos.JobSummary;
import io.pointsman.controlplane.job.JobDtos.JobView;
import io.pointsman.controlplane.job.JobDtos.LogView;
import io.pointsman.controlplane.job.JobDtos.SubmitRequest;
import io.pointsman.controlplane.security.CurrentUser;
import io.pointsman.controlplane.web.IdResponse;
import io.pointsman.controlplane.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/jobs")
class JobController {

    private final JobService service;

    JobController(JobService service) {
        this.service = service;
    }

    /** 201 for a new job, 200 if the Idempotency-Key was used before. */
    @PostMapping
    ResponseEntity<IdResponse> submit(@AuthenticationPrincipal CurrentUser user,
                                      @RequestHeader(name = "Idempotency-Key", required = false) @Size(max = 150) String idempotencyKey,
                                      @Valid @RequestBody SubmitRequest request) {
        JobStore.Submission submission = service.submit(user, request, idempotencyKey);
        return ResponseEntity.status(submission.created() ? HttpStatus.CREATED : HttpStatus.OK).body(new IdResponse(submission.jobId()));
    }

    @GetMapping
    PageResponse<JobSummary> list(@AuthenticationPrincipal CurrentUser user, @ModelAttribute JobFilter filter, Pageable page) {
        return service.list(user, filter, page);
    }

    @GetMapping("/{id}")
    JobView get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return service.get(user, id);
    }

    @GetMapping("/{id}/logs")
    List<LogView> logs(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestParam(defaultValue = "0") long after) {
        return service.logs(user, id, after);
    }

    @PostMapping("/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        service.cancel(user, id);
    }

    @PostMapping("/{id}/replay")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void replay(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        service.replay(user, id);
    }
}
