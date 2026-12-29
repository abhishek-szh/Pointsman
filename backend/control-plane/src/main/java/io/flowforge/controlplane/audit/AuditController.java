package io.flowforge.controlplane.audit;

import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.web.PageResponse;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/audit-events")
class AuditController {

    private final AuditService audit;

    AuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    PageResponse<AuditService.Entry> list(@AuthenticationPrincipal CurrentUser user, @RequestParam(required = false) String action,
                                          @PageableDefault(size = 50) Pageable page) {
        return audit.search(user, action, org.springframework.data.domain.PageRequest.of(page.getPageNumber(), page.getPageSize()));
    }
}
