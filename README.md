# oj-common

Code shared by the My Online Judge services.

- `event` — records published on `oj.submission.events`.
- `grpc` — the internal problem-service API (`src/main/proto`, stubs generated at build time) and the
  service-token interceptors every internal call goes through.
- `security`, `client`, `redis` — JWT verification through JWKS, `CurrentUser`, client fingerprints,
  shared Redis keys.
- `web` — what every servlet service answers with: the `ApiResponse` envelope (`payload`), the error
  infrastructure (`error`: `ErrorCodeSpec`, which each service's `ErrorCode` enum implements, the exceptions and
  the `OjExceptionHandler` base a service extends with `@RestControllerAdvice`), the JSON 401/403 handlers and
  the request log (registered by `OjWebAutoConfiguration`, servlet only).

- `audit` — the admin audit log: every write whose handler asks for a permission is one row of the service's own
  `t_admin_audit` (see 0.12.0).

Build with `./mvnw` (Maven 3.9.9): the protobuf plugin needs Maven ≥ 3.9.6 and runs glibc binaries
(protoc, protoc-gen-grpc-java), so Docker builds use `maven:3.9-eclipse-temurin-17`, not the Alpine image.

## 0.13.0: frozen contests

`ProblemInternal.ListFrozenContests` names the contests whose scoreboard is frozen. submission-service leaves their
submissions out of public profiles, so a profile does not tell what the board hides. Deploy problem-service first: an
older one answers UNIMPLEMENTED, and submission-service then leaves out every contest submission.

## 0.12.0: the admin audit log

A servlet service turns it on with a controller and a migration:

```java
@RestController
@RequestMapping("/api/v1/audit/identity")
public class AuditController extends OjAuditController { /* constructor */ }
```

```sql
CREATE TABLE t_admin_audit (
    id uuid NOT NULL PRIMARY KEY, created_at timestamp with time zone NOT NULL, user_id uuid,
    username character varying(255) NOT NULL, ip character varying(45), method character varying(10) NOT NULL,
    path character varying(512) NOT NULL, status integer NOT NULL);
CREATE INDEX idx_admin_audit_created ON t_admin_audit USING btree (created_at DESC);
```

From then on every POST, PUT, PATCH or DELETE whose handler has `hasAuthority` or `hasAnyAuthority` in its
`@PreAuthorize` is recorded: who, when, from which IP, the method, the path and the status answered, refused and failed
ones included. Never the body or the query string, which may carry a password. A row that cannot be written is an
ERROR line in the log and changes nothing for the caller. Reading needs the permission `audit:read`.

`ClientIpResolver` (package `client`) moved here from identity-service: `X-Forwarded-For` counts only when the mTLS peer
is the api-gateway.

## 0.10.0: the generation of a verdict

`SubmissionVerdictRecorded` carries `rejudgeCount`, the generation the verdict belongs to: the submission's
`rejudge_count` when it was judged (0 for the first verdict, n after the n-th rejudge), the same number the judging
topics carry since submission-service SP12. The envelope stays `version: 1`: the field is optional.

```json
{"submissionId":"…","problemId":"…","verdict":0,"rejudge":true,"userId":"…","contestId":null,
 "submittedAt":"2026-10-03T09:59:00Z","rejudgeCount":2}
```

Two verdicts of one submission can reach a consumer in either order: two outbox relay passes send disjoint batches
at once, and a dead letter can be replayed after a newer rejudge. A consumer keeps the newest generation it applied
and ignores a verdict of an older one. A verdict without `rejudgeCount` (a producer older than 0.10.0, or a dead
letter written before it) cannot be ordered and is applied as it arrives.

## 0.8.1: error codes and log levels

An `AppException` (and so a `RateLimitedException`) answer carries its `ErrorCodeSpec` name as `code`, next to
`status` and `message`:

```json
{"status":409,"message":"Slug already taken","code":"SLUG_TAKEN","timestamp":"20261021103000"}
```

Every other error (404 for an unknown path, 405, 415, validation, the catch-all 500) has no `code` key.

What `OjExceptionHandler` logs:

| Failure | Level | Stack trace |
|---|---|---|
| 4xx `AppException` | WARN, `CODE (status): message` | no |
| 5xx `AppException` | ERROR | yes |
| `RateLimitedException` 429 | DEBUG | no |
| `RateLimitedException` 5xx | WARN, `CODE (status), Retry-After Ns` | no |
| `ResourceNotFoundException` | DEBUG | no |
| `ResourceAlreadyExistException` | WARN | no |
| `IllegalArgumentException` with its own message | WARN | no |
| `IllegalArgumentException` whose message is withheld | WARN | yes |
| Validation failure (`MethodArgumentNotValidException`) | WARN, the failing field names | no |
| 403 for a signed-in caller | WARN | no |
| Catch-all 500 | ERROR | yes |

## 0.8.1: `PublicUserClient` misses and backoff

`PublicUserClient` (`identity`, wired when `oj.identity.base-url` is set) caches absences as well as profiles:

- A 404 from `byUsername`, or an id missing from identity's answer to `byIds`, is remembered as absent for
  `oj.identity.negative-cache-ttl` (default `60s`) and not asked again. A profile that turns up later replaces the
  absence. Profiles keep `oj.identity.cache-ttl` (default `5m`). Both share the 10 000-entry cap per map.
- After a failed call (any error but a 404) the client sends no request for 1 s, then 2 s, 4 s ... up to 30 s for
  each further consecutive failure. Any answer, a 404 included, ends the backoff. Cached entries are still served:
  `byUsername` throws `IdentityUnavailableException` ("Identity is unavailable (backing off)") for a name it must
  ask about, and `byIds` returns the cached subset.
- `oj.identity.client.skipped{call=by_username|by_ids}` counts the calls that were not sent;
  `oj.identity.client.failures{call}` counts the failed ones.

`PublicUser.avatar` is always null from identity SP14 on; the field stays for compatibility.

## 0.8.1: millisecond revocation cutoffs

Identity revokes every session of a user (role change, disable, delete) by writing two markers with the same TTL:

- `RedisKeys.tokenRevokedBefore(uid)` = `oj:token:revoked-before:<uid>`, the epoch second after the revocation
  (`RevocationCutoffs.secondsMarker`);
- `RedisKeys.tokenRevokedBeforeMillis(uid)` = `oj:token:revoked-before-ms:<uid>`, the epoch millisecond after it
  (`RevocationCutoffs.millisMarker`).

Access tokens carry `iat_ms` (`OjJwtDecoders.IAT_MS_CLAIM`), the same instant as `iat` in milliseconds.
`RevocationCutoffs.revoked(iat, iatMs, secondsCutoff, millisCutoff)` is the rule the gateway applies:

| Token | Markers present | Revoked when |
|---|---|---|
| has `iat_ms` | millisecond marker at least as new as the seconds marker (or no seconds marker) | `iat_ms < millisCutoff` |
| has `iat_ms` | millisecond marker older than the seconds marker (stale) | `iat < secondsCutoff` |
| has `iat_ms` | seconds marker only (an older identity) | `iat < secondsCutoff` |
| no `iat_ms` (minted before the upgrade) | seconds marker | `iat < secondsCutoff` |
| any | none | never |

So a login later in the same second as the revocation keeps working, and every mix of old and new identity and
gateway keeps at least today's whole-second rule. A millisecond marker counts only when
`(millisCutoff - 1) / 1000 >= secondsCutoff - 1`, which a pair written together always satisfies; an identity rolled
back alone, or a second write that failed, can leave a stale millisecond key that must not hide a newer seconds marker. A marker that is not a number throws `NumberFormatException`.
