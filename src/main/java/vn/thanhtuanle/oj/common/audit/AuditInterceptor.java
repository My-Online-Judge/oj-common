package vn.thanhtuanle.oj.common.audit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import vn.thanhtuanle.oj.common.client.ClientFingerprint;
import vn.thanhtuanle.oj.common.client.ClientIpResolver;
import vn.thanhtuanle.oj.common.security.OjJwtDecoders;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Records every write whose handler asks for a permission ({@code hasAuthority} or {@code hasAnyAuthority} in its
 * {@code @PreAuthorize}), so a new admin endpoint is covered without doing anything. What a user does to their own
 * account ({@code isAuthenticated()}) is not an admin action.
 *
 * <p>A refusal by the service's SecurityFilterChain never reaches a handler and is not recorded.
 */
@Slf4j
@RequiredArgsConstructor
public class AuditInterceptor implements HandlerInterceptor {

    static final int PATH_MAX = 512;
    static final int USERNAME_MAX = 255;
    static final int IP_MAX = 45;
    private static final Set<String> READS =
            Set.of(HttpMethod.GET.name(), HttpMethod.HEAD.name(), HttpMethod.OPTIONS.name());

    private final AuditLog auditLog;

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        if (READS.contains(request.getMethod()) || !asksForAPermission(handler)) {
            return;
        }
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller == null || caller instanceof AnonymousAuthenticationToken) {
            return;
        }
        // An exception no handler turned into an answer: the container will answer 500.
        int status = ex == null ? response.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        try {
            auditLog.add(new AuditEntry(UUID.randomUUID(), Instant.now(), userId(caller),
                    ClientFingerprint.truncate(caller.getName(), USERNAME_MAX),
                    ClientFingerprint.truncate(ClientIpResolver.resolve(request), IP_MAX), request.getMethod(),
                    ClientFingerprint.truncate(request.getRequestURI(), PATH_MAX), status));
        } catch (RuntimeException e) {
            // The action is done and its answer decided: failing now would only hide that.
            log.error("Could not record the admin action {} {} by {} ({})", request.getMethod(),
                    request.getRequestURI(), caller.getName(), status, e);
        }
    }

    private static boolean asksForAPermission(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        PreAuthorize rule = method.getMethodAnnotation(PreAuthorize.class);
        return rule != null && (rule.value().contains("hasAuthority(") || rule.value().contains("hasAnyAuthority("));
    }

    private static UUID userId(Authentication caller) {
        return caller instanceof JwtAuthenticationToken jwt
                ? UUID.fromString(jwt.getToken().getClaimAsString(OjJwtDecoders.UID_CLAIM)) : null;
    }
}
