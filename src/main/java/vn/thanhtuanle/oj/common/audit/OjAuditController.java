package vn.thanhtuanle.oj.common.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;

import java.util.List;

/**
 * Reads a service's own admin actions. A service turns its audit log on by declaring
 * {@code @RestController @RequestMapping("/api/v1/audit/<service>") class AuditController extends OjAuditController}
 * and creating {@code t_admin_audit}. (Not a stereotype here: the services scan {@code vn.thanhtuanle}.)
 */
@RequiredArgsConstructor
public abstract class OjAuditController {

    private final AuditLog auditLog;

    @GetMapping
    @PreAuthorize("hasAuthority('audit:read')")
    public ApiResponse<List<AuditEntry>> list(@RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "20") int size,
                                              @RequestParam(required = false) String username) {
        return ApiResponse.success(auditLog.list(page, size, username));
    }
}
