package vn.thanhtuanle.oj.common.audit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.WebApplicationContext;
import vn.thanhtuanle.oj.common.web.error.OjExceptionHandler;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = OjAuditTest.App.class)
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:audit;MODE=PostgreSQL")
@ExtendWith(OutputCaptureExtension.class)
class OjAuditTest {

    private static final UUID USER = UUID.randomUUID();
    private static final String TABLE = """
            CREATE TABLE t_admin_audit (
                id uuid NOT NULL PRIMARY KEY, created_at timestamp with time zone NOT NULL, user_id uuid,
                username character varying(255) NOT NULL, ip character varying(45), method character varying(10) NOT NULL,
                path character varying(512) NOT NULL, status integer NOT NULL)""";

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        jdbc.execute("DROP TABLE IF EXISTS t_admin_audit");
        jdbc.execute(TABLE);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    private int perform(MockHttpServletRequestBuilder request, Authentication as) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(as);
        try {
            return mvc.perform(request).andReturn().getResponse().getStatus();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static Authentication user(String name, String... authorities) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "RS256").subject(name).claim("uid", USER.toString()).build();
        return new JwtAuthenticationToken(jwt, AuthorityUtils.createAuthorityList(authorities), name);
    }

    private static MockHttpServletRequestBuilder send(String path) {
        return post(path).contentType("application/json").content("{\"password\":\"hunter2-secret\"}");
    }

    private Map<String, Object> onlyRow() {
        return jdbc.queryForMap("SELECT * FROM t_admin_audit");
    }

    private int rows() {
        return jdbc.queryForObject("SELECT count(*) FROM t_admin_audit", Integer.class);
    }

    @Test
    void recordsWhoDidWhatButNeverWhatWasSent() throws Exception {
        assertThat(perform(send("/things?token=query-secret"), user("root", "thing:write"))).isEqualTo(200);

        Map<String, Object> row = onlyRow();
        assertThat(row).containsEntry("username", "root").containsEntry("user_id", USER)
                .containsEntry("ip", "127.0.0.1").containsEntry("method", "POST").containsEntry("path", "/things")
                .containsEntry("status", 200);
        assertThat(row.toString()).doesNotContain("secret");
    }

    @Test
    void recordsARefusedAndAFailedActionWithItsStatus() throws Exception {
        assertThat(perform(send("/things"), user("eve", "other"))).isEqualTo(403);
        assertThat(perform(send("/things/broken"), user("root", "thing:write"))).isEqualTo(500);

        assertThat(jdbc.queryForList("SELECT status FROM t_admin_audit ORDER BY status", Integer.class))
                .containsExactly(403, 500);
    }

    @Test
    void ignoresReadsOwnActionsAndAnonymousCallers() throws Exception {
        perform(get("/things"), user("root", "thing:write"));
        perform(send("/things/mine"), user("alice"));
        assertThat(perform(send("/things"), new AnonymousAuthenticationToken("k", "anonymousUser",
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")))).isEqualTo(401);

        assertThat(rows()).isZero();
    }

    @Test
    void anActionStillSucceedsWhenItCannotBeRecorded(CapturedOutput output) throws Exception {
        jdbc.execute("DROP TABLE t_admin_audit");

        assertThat(perform(send("/things"), user("root", "thing:write"))).isEqualTo(200);

        assertThat(output).contains("Could not record the admin action POST /things by root (200)");
    }

    @Test
    void listsTheNewestFirstAndByUsername() throws Exception {
        perform(send("/things"), user("Root", "thing:write"));
        perform(send("/things/broken"), user("other", "thing:write"));

        SecurityContextHolder.getContext().setAuthentication(user("root", "audit:read"));
        mvc.perform(get("/api/v1/audit/test")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].path").value("/things/broken"))
                .andExpect(jsonPath("$.pagination.totalElements").value(2));
        mvc.perform(get("/api/v1/audit/test?username=root&size=1000")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].username").value("Root"))
                .andExpect(jsonPath("$.pagination.size").value(100));
        mvc.perform(get("/api/v1/audit/test?page=-1")).andExpect(status().isBadRequest());
        SecurityContextHolder.clearContext();
    }

    @Test
    void readingNeedsItsPermission() throws Exception {
        assertThat(perform(get("/api/v1/audit/test"), user("root", "thing:write"))).isEqualTo(403);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
            JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, WebMvcAutoConfiguration.class,
            OjAuditAutoConfiguration.class})
    @Import({Things.class, TestAuditController.class, Errors.class})
    static class App {
    }

    @RestController
    @RequestMapping("/api/v1/audit/test")
    static class TestAuditController extends OjAuditController {
        TestAuditController(AuditLog auditLog) {
            super(auditLog);
        }
    }

    @RestControllerAdvice
    static class Errors extends OjExceptionHandler {
    }

    @RestController
    static class Things {
        @GetMapping("/things")
        @PreAuthorize("hasAuthority('thing:write')")
        public String read() {
            return "ok";
        }

        @PostMapping("/things")
        @PreAuthorize("hasAuthority('thing:write')")
        public String write(@RequestBody Map<String, String> body) {
            return "ok";
        }

        @PostMapping("/things/broken")
        @PreAuthorize("hasAnyAuthority('thing:write', 'thing:other')")
        public String broken() {
            throw new IllegalStateException("broken");
        }

        @PostMapping("/things/mine")
        @PreAuthorize("isAuthenticated()")
        public String mine() {
            return "ok";
        }
    }
}
