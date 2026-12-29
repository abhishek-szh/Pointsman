package io.flowforge.controlplane.dashboard;

import io.flowforge.controlplane.dashboard.DashboardService.Overview;
import io.flowforge.controlplane.dashboard.DashboardService.Window;
import io.flowforge.controlplane.dashboard.DashboardService.WorkerView;
import io.flowforge.controlplane.security.CurrentUser;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class DashboardController {

    private final DashboardService service;

    DashboardController(DashboardService service) {
        this.service = service;
    }

    @GetMapping("/dashboard/overview")
    Overview overview(@AuthenticationPrincipal CurrentUser user, @RequestParam(defaultValue = "HOUR") Window window) {
        return service.overview(user, window);
    }

    @GetMapping("/workers")
    List<WorkerView> workers() {
        return service.workers();
    }

    @GetMapping("/task-types")
    List<String> taskTypes() {
        return service.taskTypes();
    }
}
