package vn.thanhtuanle.oj.common.audit;

import java.time.Instant;
import java.util.UUID;

/**
 * One admin action. It never holds what was sent (a body may carry a password), only which endpoint was called.
 *
 * @param userId   the caller's id; a username may belong to another account later
 * @param status   the HTTP status the caller got: a refused or failed action is recorded too
 */
public record AuditEntry(UUID id, Instant createdAt, UUID userId, String username, String ip, String method,
                         String path, int status) {
}
