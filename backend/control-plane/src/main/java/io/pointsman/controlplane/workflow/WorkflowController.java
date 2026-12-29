package io.pointsman.controlplane.workflow;

import io.pointsman.common.workflow.RunEngine;
import io.pointsman.controlplane.security.CurrentUser;
import io.pointsman.controlplane.web.IdResponse;
import io.pointsman.controlplane.web.PageResponse;
import io.pointsman.controlplane.workflow.WorkflowDtos.GraphDto;
import io.pointsman.controlplane.workflow.WorkflowDtos.RunRequest;
import io.pointsman.controlplane.workflow.WorkflowDtos.RunSummary;
import io.pointsman.controlplane.workflow.WorkflowDtos.RunView;
import io.pointsman.controlplane.workflow.WorkflowDtos.ValidationResult;
import io.pointsman.controlplane.workflow.WorkflowDtos.VersionView;
import io.pointsman.controlplane.workflow.WorkflowDtos.WorkflowRequest;
import io.pointsman.controlplane.workflow.WorkflowDtos.WorkflowSummary;
import io.pointsman.controlplane.workflow.WorkflowDtos.WorkflowView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class WorkflowController {

    record CancelledResponse(int cancelledRuns) {
    }

    private final WorkflowService workflows;
    private final RunService runs;

    WorkflowController(WorkflowService workflows, RunService runs) {
        this.workflows = workflows;
        this.runs = runs;
    }

    @GetMapping("/workflows")
    List<WorkflowSummary> list(@AuthenticationPrincipal CurrentUser user) {
        return workflows.list(user);
    }

    @PostMapping("/workflows")
    @ResponseStatus(HttpStatus.CREATED)
    WorkflowView create(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody WorkflowRequest request) {
        return workflows.create(user, request);
    }

    @PostMapping("/workflows/validate")
    ValidationResult validate(@Valid @RequestBody GraphDto graph) {
        return workflows.validate(graph);
    }

    @GetMapping("/workflows/{id}")
    WorkflowView get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @RequestParam(required = false) Integer version) {
        return workflows.get(user, id, version);
    }

    @PutMapping("/workflows/{id}")
    WorkflowView update(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @Valid @RequestBody WorkflowRequest request) {
        return workflows.update(user, id, request);
    }

    @GetMapping("/workflows/{id}/versions")
    List<VersionView> versions(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return workflows.versions(user, id);
    }

    @PostMapping("/workflows/{id}/activate")
    WorkflowView activate(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return workflows.activate(user, id);
    }

    @PostMapping("/workflows/{id}/deactivate")
    WorkflowView deactivate(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return workflows.deactivate(user, id);
    }

    @PostMapping("/workflows/{id}/pause")
    WorkflowView pause(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return workflows.pause(user, id);
    }

    @PostMapping("/workflows/{id}/resume")
    WorkflowView resume(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return workflows.resume(user, id);
    }

    @PostMapping("/workflows/{id}/cancel")
    CancelledResponse cancelRuns(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return new CancelledResponse(runs.cancelAll(user, id));
    }

    @PostMapping("/workflows/{id}/runs")
    ResponseEntity<IdResponse> start(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id,
                                     @RequestHeader(name = "Idempotency-Key", required = false) @Size(max = 150) String idempotencyKey,
                                     @RequestBody(required = false) RunRequest request) {
        RunEngine.Started started = runs.start(user, id, request == null ? null : request.input(), idempotencyKey);
        return ResponseEntity.status(started.created() ? HttpStatus.CREATED : HttpStatus.OK).body(new IdResponse(started.runId()));
    }

    @GetMapping("/runs")
    PageResponse<RunSummary> runs(@AuthenticationPrincipal CurrentUser user, @RequestParam(required = false) UUID workflowId, Pageable page) {
        return runs.list(user, workflowId, page);
    }

    @GetMapping("/runs/{id}")
    RunView run(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return runs.get(user, id);
    }

    @PostMapping("/runs/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancelRun(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        runs.cancel(user, id);
    }
}
