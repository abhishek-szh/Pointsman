package io.pointsman.controlplane.queue;

import io.pointsman.controlplane.queue.QueueService.PolicyRequest;
import io.pointsman.controlplane.queue.QueueService.PolicyView;
import io.pointsman.controlplane.queue.QueueService.QueueRequest;
import io.pointsman.controlplane.queue.QueueService.QueueView;
import io.pointsman.controlplane.security.CurrentUser;
import io.pointsman.controlplane.web.IdResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class QueueController {

    private final QueueService service;

    QueueController(QueueService service) {
        this.service = service;
    }

    @GetMapping("/queues")
    List<QueueView> queues(@AuthenticationPrincipal CurrentUser user) {
        return service.queues(user);
    }

    @PostMapping("/queues")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createQueue(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody QueueRequest request) {
        return new IdResponse(service.createQueue(user, request));
    }

    @PutMapping("/queues/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateQueue(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @Valid @RequestBody QueueRequest request) {
        service.updateQueue(user, id, request);
    }

    @DeleteMapping("/queues/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteQueue(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        service.deleteQueue(user, id);
    }

    @GetMapping("/retry-policies")
    List<PolicyView> policies(@AuthenticationPrincipal CurrentUser user) {
        return service.policies(user);
    }

    @PostMapping("/retry-policies")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createPolicy(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody PolicyRequest request) {
        return new IdResponse(service.createPolicy(user, request));
    }

    @PutMapping("/retry-policies/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updatePolicy(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @Valid @RequestBody PolicyRequest request) {
        service.updatePolicy(user, id, request);
    }

    @DeleteMapping("/retry-policies/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deletePolicy(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        service.deletePolicy(user, id);
    }
}
