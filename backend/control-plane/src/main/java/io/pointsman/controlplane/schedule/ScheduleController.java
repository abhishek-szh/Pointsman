package io.pointsman.controlplane.schedule;

import io.pointsman.controlplane.schedule.ScheduleService.ScheduleRequest;
import io.pointsman.controlplane.schedule.ScheduleService.ScheduleView;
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
@RequestMapping("/api/v1/schedules")
class ScheduleController {

    private final ScheduleService service;

    ScheduleController(ScheduleService service) {
        this.service = service;
    }

    @GetMapping
    List<ScheduleView> list(@AuthenticationPrincipal CurrentUser user) {
        return service.list(user);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse create(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody ScheduleRequest request) {
        return new IdResponse(service.create(user, request));
    }

    @PutMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void update(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @Valid @RequestBody ScheduleRequest request) {
        service.update(user, id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        service.delete(user, id);
    }
}
