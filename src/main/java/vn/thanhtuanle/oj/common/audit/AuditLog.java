package vn.thanhtuanle.oj.common.audit;

import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.thanhtuanle.oj.common.web.payload.PageResponse;
import vn.thanhtuanle.oj.common.web.payload.PageSizes;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The admin actions of one service, in its own database's {@code t_admin_audit} (each service's Flyway creates it).
 * shortcut: rows are never deleted, add a retention job when the table passes a few million rows.
 */
public class AuditLog {

    private final JdbcTemplate jdbc;

    public AuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void add(AuditEntry e) {
        jdbc.update("""
                INSERT INTO t_admin_audit (id, created_at, user_id, username, ip, method, path, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                e.id(), Timestamp.from(e.createdAt()), e.userId(), e.username(), e.ip(), e.method(), e.path(),
                e.status());
    }

    /** The newest first; {@code username} narrows it to one caller, in any case. */
    PageResponse<AuditEntry> list(int page, int size, String username) {
        PageRequest request = PageRequest.of(page, PageSizes.cap(size));
        boolean everyone = username == null || username.isBlank();
        String where = everyone ? "" : " WHERE lower(username) = lower(?)";
        List<Object> args = new ArrayList<>(everyone ? List.of() : List.of(username.trim()));
        Long total = jdbc.queryForObject("SELECT count(*) FROM t_admin_audit" + where, Long.class, args.toArray());
        args.add(request.getPageSize());
        args.add(request.getOffset());
        List<AuditEntry> rows = jdbc.query("""
                SELECT id, created_at, user_id, username, ip, method, path, status FROM t_admin_audit%s
                ORDER BY created_at DESC, id LIMIT ? OFFSET ?""".formatted(where),
                (rs, n) -> new AuditEntry(rs.getObject("id", UUID.class), rs.getTimestamp("created_at").toInstant(),
                        rs.getObject("user_id", UUID.class), rs.getString("username"), rs.getString("ip"),
                        rs.getString("method"), rs.getString("path"), rs.getInt("status")),
                args.toArray());
        return PageResponse.of(new PageImpl<>(rows, request, total == null ? 0 : total));
    }
}
