# Project purpose

* `agent-orchestrator-mcp` is a custom Model Context Protocol (MCP) server for AI agents. At a high level, it will let agents register themselves and communicate with one another through the server.

* The server implements in-memory agent registration and question/answer messaging through ten Spring AI tools (default: stateless HTTP MCP endpoint `/mcp`): `get_instructions`, `register`, `list_agents`, `ask_question`, `answer_question`, `poll_updates`, `get_question`, `get_answer`, `cancel_question`, and `unregister`.

* Client-neutral workflow guidance for any MCP-capable agent lives in one place, `spring.ai.mcp.server.instructions` in `application.yaml`. It is delivered through the standard MCP `initialize` result (`instructions`) and, for clients that do not surface server instructions, through the token-free, parameterless `get_instructions` tool, which returns the same text from `McpServerProperties` (or `AgentTools.FALLBACK_INSTRUCTIONS` when the property is blank). The template uses `{questionTimeout}`, `{answerRetention}`, `{agentIdleTimeout}`, `{excerptLength}`, `{maxTextLength}`, and `{resultFormat}` tokens (not Spring `${}` placeholders); `McpInstructionsRenderer`, a `BeanPostProcessor` on `McpServerProperties`, replaces them with the parsed `McpProperties.eviction()` durations in words (`TextUtils.describe`, e.g. "10 minutes"), the `ConversationService` constants, and the result-format note. Tool descriptions are annotation constants: they build the excerpt and text-length numbers from the same `ConversationService` constants, but never state durations; they refer to `expiresAt`, `retainedUntil`, or the server instructions instead, so they cannot disagree with the configuration. Keep the guide free of client-specific wording, and update it, `README.md`, and `EXAMPLE-PROMPT.md` whenever the tool workflow changes.

* To save tokens, full message texts are never returned in bulk. `poll_updates` returns a `ConversationSnapshot` whose `QuestionHeader`/`AnswerHeader` entries carry `textLength`, an `excerpt` of at most `ConversationService.EXCERPT_LENGTH` (512) Java characters, and an explicit `truncated` flag. Short texts are therefore complete in the snapshot; only truncated ones need `get_question` (recipient only, unanswered questions only, returns `PendingQuestion`; answered questions fail with "Question already answered") or `get_answer` (sender only). `TextUtils.excerpt` never splits a surrogate pair (the excerpt is then one character shorter). Write tools do not echo texts back: `ask_question` and `cancel_question` return `SentQuestion`, `answer_question` returns `SentAnswer`; each carries `textLength` instead.

* Polls return immediately; no long polling or push delivery. Tools use `@McpTool` and are discovered automatically by the Spring AI MCP annotation scanner. Do not register a `MethodToolCallbackProvider` for them. Every tool parameter carries an `@McpToolParam` description.

* Instructions, discovery, polling, and the `get_*` fetch tools advertise read-only hints (polls and fetches only refresh the caller's activity timestamp; `get_instructions` and `list_agents` touch no agent state). `register`, `ask_question`, and `answer_question` advertise idempotent, non-destructive behavior; `cancel_question` and `unregister` advertise idempotent, destructive behavior. All tools operate on this server's in-memory state.

## Connection configuration

* `MCP_PROTOCOL` selects `SSE`, `STREAMABLE`, or `STATELESS` (default) at startup. `MCP_BANNER_FORMAT` selects `JSON` (default) or `TOON` for a startup connection banner.

* The banner runs after server startup, using the actual bound port, servlet context path, and configured transport endpoint. It prints a localhost client `mcpServers` configuration; remote/Docker clients may need to adjust the address.

* The banner format setting controls only the banner and `/mcp/config`, not tool results or MCP wire messages; keep its JSON default, since most clients expect JSON configuration. Spring properties: `spring.ai.mcp.server.protocol` and `mcp.banner.format`. SSE defaults to `/sse`; other transports default to `/mcp`.

* Structured tool results are encoded by `ToolResultEncoder` according to `mcp.tool-result.format` (`MCP_TOOL_RESULT_FORMAT`, `McpProperties.toolResult()`): `TOON` (default) or compact `JSON`. All tools except `get_instructions` return `String`s produced by the encoder; the records remain the internal model. `get_instructions` returns raw text, and errors are plain messages. The `{resultFormat}` instructions token explains TOON briefly so agents unfamiliar with it can read results. HTTP tests decode results with `JToon.decodeToJson` before structural assertions.

* TOON encoding uses `dev.toonformat:jtoon` after serialization through Spring's injected `JsonMapper`; JSON and TOON share the same configuration object.

* Public `GET /mcp/config` returns the client configuration, defaulting to JSON. Use `?format=JSON` or `?format=TOON`; unsupported formats return HTTP 400.

## Admin API

* A REST API under `/api/admin` (`AdminController`, same server and port as MCP) serves dashboards with plain JSON: `GET /agents`, `GET /questions` (filters `from`, `to`, `status=pending|answered`), `GET /questions/{id}` (full texts, roles), `GET /stats`, the SSE stream `GET /events`, and `DELETE /agents/{id}` / `DELETE /questions/{id}` (204, or 404 for unknown or expired ids). It shows all agents and conversations; the MCP tools are unchanged. Admin removals go through `ConversationService.removeAgentForAdmin` / `removeQuestionForAdmin` and emit `agent-unregistered` / `question-cancelled` with `by: "admin"`.

* It is disabled unless `mcp.admin.token` (`MCP_ADMIN_TOKEN`) is set. When it is unset, every `/api/admin/**` path returns 404. `AdminAuthFilter` requires `Authorization: Bearer <token>`: it compares in constant time, does not accept the token in a query parameter, and returns 401 with `WWW-Authenticate: Bearer`. `AdminWebConfiguration` registers the auth filter for `/api/admin/*`. It runs after `McpOriginFilter` and the global CORS filter, so preflight requests need no token and 401 responses carry CORS headers. Responses never contain agent tokens or request IDs. Errors use `AdminError` (`{"error": "bad_request|unauthorized|not_found|too_many_requests", "message": ...}`). Admin code throws a subclass of the sealed `com.vulinh.exception.AdminException`, one per status: `AdminBadRequestException` (400), `AdminUnauthorizedException` (401) and `AdminNotFoundException` (404) and `AdminTooManyRequestsException` (429, more than `AdminEventBroadcaster.MAX_SUBSCRIBERS` (32) open event streams; each stream also ends after `STREAM_TIMEOUT` (30 minutes) so tokens are rechecked on reconnect). The global `AdminExceptionHandler` advice has one handler per subclass. Each handler sets its status with `@ResponseStatus`, returns `AdminError` directly (no `ResponseEntity`), and sets the JSON content type on the servlet response first so content negotiation is skipped; the 401 handler also adds `WWW-Authenticate: Bearer`. To add a status, add a subclass, list it in `permits`, and add a matching handler. `AdminAuthFilter` does not write responses itself; it passes its rejections to Spring's `handlerExceptionResolver` bean (`AdminWebConfiguration.resolve`). Unknown admin paths are served by a fallback `SimpleUrlHandlerMapping` for `/api/admin` and `/api/admin/**` (`AdminWebConfiguration.FALLBACK_ORDER`, after the controllers and before static resources) that resolves an `AdminNotFoundException` the same way; known paths with a wrong method or `Accept` still get Spring's 405 or 406. Do not add a catch-all controller mapping, which would turn those into 404s. The advice must stay global, because the filter and the fallback resolve exceptions without a handler and scoped advice is skipped. It must handle only `AdminException`, so MCP and `/mcp/config` errors, and Spring's own exceptions such as `NoResourceFoundException`, are unaffected.

* Admin DTOs live in `com.vulinh.data.admin`. Instants are ISO-8601 and durations are whole seconds, rounded up (`AdminService.seconds`) so sub-second settings never read as 0. Path and query ids must be canonical 36-character UUIDs (`UUID.fromString` alone also accepts short forms such as `1-2-3-4-5`); anything else is 400. Lists are `AdminList` (`serverTime`, `seq`, `items`), newest question first. They exclude expired entries; `/stats` counts include entries awaiting cleanup.

* `ConversationService` and `AgentRegistry` publish `AdminEvent`s to an `AdminEventSink` (tests use `AdminEventSink.NONE` through the legacy constructors) while holding the lock that guards the change: registrations under the agent lock, everything else under the conversation lock. `AdminEventBroadcaster` assigns the global `seq` and enqueues events while holding its monitor, iterating subscribers under that same monitor so a new subscriber receives `hello` first and only later events. Each subscriber has its own bounded queue (`SUBSCRIBER_QUEUE_CAPACITY`, 1024) drained by its own virtual thread, so a stalled client blocks only itself. When its queue overflows, that subscriber is dropped: its queue is cleared and a stop marker enqueued, and its sender completes the emitter once its blocked write returns or times out. Do not complete or interrupt an emitter from another thread, because `send` and `complete` share the emitter's write lock. `publish` and `heartbeat` never block or throw, because the change being reported has already been applied (`AdminEventSink` contract). It sends `hello` (`runId`, current `seq`) on connect and `heartbeat` events (no seq) every `mcp.admin.heartbeat-interval` (default 15s). `AdminHeartbeatScheduler` and `CoordinationEviction` are `SchedulingConfigurer`s that register fixed-delay tasks from `McpProperties` (`admin().heartbeatInterval()`, `eviction().interval()`); do not use `@Scheduled` placeholders for `mcp.*` settings, because they bypass the record's defaults and validation. A subscriber's sender always unregisters it and completes its emitter in a `finally` block, whatever stops it (drop, shutdown, disconnect, or an unexpected `RuntimeException` such as a serialization failure), so no stream stays open without a reader. Expiry and idle-eviction events come only from scheduled cleanup, up to one interval late and never when cleanup is disabled, while snapshots already hide expired entries; dashboards must hide questions past `expiresAt` (or `retainedUntil` once answered) themselves. `AdminService.agents()` counts pending questions with `ConversationService.pendingCountsForAdmin()` rather than building summaries under the locks, and reports `evictsAt` as null when `mcp.eviction.enabled` is false. `AdminService` takes snapshots through `ConversationService.readConsistently` (conversation then agent read lock), so a snapshot's `seq` is exactly the last event it reflects. Agent removals publish one event with `removedQuestions` and no per-question events; expiry events come from scheduled cleanup.

* The controller reuses `McpConnectionBanner` endpoint selection and rendering, using the incoming request's base URL rather than the startup URL. `server.forward-headers-strategy` defaults to `framework` (`SERVER_FORWARD_HEADERS_STRATEGY`) so `X-Forwarded-*` headers from a reverse proxy are reflected.

* The server binds to `server.address`, default `0.0.0.0` (`SERVER_ADDRESS`), because on-premise deployments are expected to be reachable from other machines. Set `SERVER_ADDRESS=127.0.0.1` for workstation-only use. The Docker image also sets `SERVER_ADDRESS=0.0.0.0` explicitly, and the debug scripts publish the host port on all interfaces. The startup banner uses the bound address when it is specific (IPv6 literals in brackets) and `localhost` for wildcard or unset addresses.

* `McpOriginFilter` rejects requests whose `Origin` header does not match `mcp.security.allowed-origin-patterns` (`MCP_SECURITY_ALLOWED_ORIGIN_PATTERNS`, comma-separated Spring CORS origin patterns) with HTTP 403. The default allows `localhost`, `127.0.0.1`, and `[::1]` on any port over HTTP or HTTPS. Requests without `Origin` (ordinary MCP clients) are allowed; this follows the MCP Streamable HTTP DNS-rebinding guidance. Allowed origins then get CORS headers on **every** path (MCP transports, `/mcp/config`, the admin API) from `CorsWebConfiguration`, a `CorsFilter` ordered right after `McpOriginFilter`. It is shaped by `mcp.security.cors` (`McpProperties.Cors`): `allowed-methods` (default GET, HEAD, POST, DELETE, OPTIONS), `allowed-headers` (Authorization, Content-Type, Accept, Cache-Control, Last-Event-ID, Mcp-Session-Id, Mcp-Protocol-Version), `exposed-headers` (Mcp-Session-Id, WWW-Authenticate) and `max-age` (30m). Credentials are never allowed. Without CORS headers, browsers report a CORS error even when `McpOriginFilter` accepted the origin. Browser requests with a method outside `allowed-methods` (for example PUT or PATCH) are rejected with 403. The security chain starts with `HealthCheckExemptionFilter` (`Ordered.HIGHEST_PRECEDENCE`): it marks `GET`/`HEAD` requests to `/actuator/health` and its groups (container-normalized servlet path, never the raw URI) as exempt, and both `McpOriginFilter` and the CORS filter skip exempt requests via `shouldNotFilter`. Order: health exemption, then `McpOriginFilter` (+10), CORS (+20), admin auth (+30). The `McpProperties.Admin` record and its Lombok builder both override `toString` to mask the token; `@ToString.Exclude` does not affect the builder's generated `toString`.

## Retention and eviction

* Limits are 256 agents, 8912 questions, 8912 answers, and 1024 retained questions per sender (so one agent cannot exhaust the shared question capacity). Creating an entry above a limit fails without changing state. Questions and answers accept up to 32768 Java characters. Names accept up to 64 characters after normalization (raw input up to 4096); roles up to 1024.

* A single `CoordinationEviction` scheduled job (a `SchedulingConfigurer` reading `McpProperties.eviction().interval()`) calls `ConversationService.evictExpiredEntries()` every `mcp.eviction.interval` (`MCP_EVICTION_INTERVAL`, default `30s`; a blank value uses the default). Thresholds: `mcp.eviction.question-timeout` (`MCP_EVICTION_QUESTION_TIMEOUT`), `mcp.eviction.answer-retention` (`MCP_EVICTION_ANSWER_RETENTION`), and `mcp.eviction.agent-idle-timeout` (`MCP_EVICTION_AGENT_IDLE_TIMEOUT`), e.g. `10m` or `30s`. `McpProperties.Eviction` binds `mcp.eviction`; its compact constructor defaults the interval to 30 seconds, the three thresholds to 10 minutes, enabled to true, and rejects non-positive durations. Set `mcp.eviction.enabled=false` (`MCP_EVICTION_ENABLED=false`) to stop `CoordinationEviction` from registering its task. The bean always exists and decides from the bound `McpProperties.Eviction.enabled()` (any Spring boolean such as `on`; blank means the default), never from `@ConditionalOnProperty` string matching, so the job, `/api/admin/stats` and `evictsAt` cannot disagree. Disabling cleanup does not disable expiration checks; expired entries remain retained until manual cleanup or restart.

* Time comes from an injected `java.time.Clock` bean (`CoordinationConfiguration`, system UTC). Tests use `MutableClock` instead of mocking `Instant.now()`.

* Agents idle for at least the configured agent idle timeout (default 10 minutes) are evicted together with their registration request IDs and tokens, freeing names and capacity. `unregister` removes an agent immediately in the same way.

* Registration retries and calls with a valid caller token to ask, answer, cancel, poll, or fetch refresh activity (including calls that subsequently fail validation). Listing agents and receiving messages do not refresh activity. Polls and fetches keep shared conversation read locks.

* Agent activity is stored as an Instant on the immutable Agent record and updated using its wither under the agent write lock. `AgentRegistry` keeps a private `Entry` record per agent (agent, token, registration request ID, normalized requested name) plus request-ID and token indexes, so retries return the current registration and token.

* Agent activity updates and eviction use the agent write lock; validation and listing use the agent read lock. Agent responses include lastActivity.

* Questions carry `createdAt` and `expiresAt`; answers carry `createdAt` and `retainedUntil`. Unanswered questions expire at `expiresAt` (question timeout from creation), independently of polling or retries. Answered conversations expire at the answer's `retainedUntil` (answer retention from answering). Expired question IDs produce the same error as unknown IDs, even before cleanup; only scheduled cleanup removes them.

* Request IDs may be reused for new questions after removal (scheduled cleanup, cancellation, or participant eviction). Until removal, retries fail as unknown questions and expired entries count toward capacity. Agent eviction or unregistration removes every question where the agent is sender or recipient, together with answers and indexes. `ConversationService` indexes questions by (sender, request ID) and counts retained questions per sender; all removals go through one helper that keeps those indexes consistent.

* `cancel_question` lets the sender remove its question and any answer at any time before expiry.

* An evicted or unregistered agent must register again and receives a new UUID and token, which cannot access removed conversations. There is no persistence. Answered questions no longer appear in `poll_updates` `incoming`, but their answers stay in the sender's `answered` list and remain readable through `get_answer` until `retainedUntil`. `QuestionHeader` and `PendingQuestion` include the sender's name and role.

* Limits count retained entries, including answered questions.

## Concurrency and ownership

* Concurrency uses two independent `ReadWriteLock` instances through Lombok `@Locked.Read`/`@Locked.Write`: agents/registrations and questions/answers.

* `AgentRegistry` owns the registration maps and agent lock; `ConversationService` owns question/answer maps and the conversation lock, and delegates participant validation to the registry.

* `AgentTools` is a stateless MCP bridge containing tool annotations and delegation only. Shared validation helpers stay internal to the service package in `CoordinationValidation`.

* Polls share read locks; writers exclude readers and other writers on their own lock. Reads are concurrent, not lock-free. When both locks are needed, acquire the conversation lock before the agent lock; never acquire them in reverse.

* Keep questions and answers under the same lock for consistent pending views, atomic request deduplication, capacity checks, and immutable answers.

## Registration and messaging

* Registration takes a caller-generated UUID `requestId`, `preferredName`, and `role`, and returns a `Registration` with the public UUID `id`, unique name, role, last activity, and a private UUID `token`. Every other caller-scoped tool takes `token`; recipients are addressed by public `id`. Registration retries compare the normalized requested name and role exactly.

* Collision suffixes (`~2`, `~3`, ...) truncate the base name so suffixed names stay within 64 characters.

* Names and roles are normalized using `TextUtils.normalizeText` in the Agent compact constructor (root-locale lowercase, trimmed and collapsed whitespace).

* Connection transport types use the same normalization; URLs, request IDs, and message bodies retain their content. Names may contain letters, digits, underscores, and hyphens; collisions receive a `~2`, `~3`, etc. suffix.

* Agent IDs, tokens, and question IDs use `java.util.UUID`; tool callers supply UUID strings as `token`, `to`, and `questionId`. All application randomness (agent IDs, tokens, question IDs, the conversation run ID, the admin `runId`) comes from the one shared `SecureRandom` in `com.vulinh.utils.SecureRandomUtils` (`randomUuid()`, `nextLong(origin, bound)`); do not call `new SecureRandom()` or `UUID.randomUUID()` in application code. Tests may use `UUID.randomUUID()` for request IDs. Registration request IDs are globally scoped UUIDs. Question request IDs use `java.util.UUID` and are scoped to the sender.

* Reuse the same request ID and identical payload on retries; conflicting reuse fails. Answers are immutable and retryable with identical text.

* `ConversationService` keeps a monotonic change counter, incremented under the conversation write lock whenever a question or answer is created; per-entry change numbers live in internal maps (not on the DTOs) and are removed by the shared removal helper. Each server run picks a random run ID in `[1, MAX_RUN_ID)` (`SecureRandom`, 2^20 values) and the counter starts at `runId << 32` (`sequenceOrigin`), so cursors from another run fall outside the current run's range regardless of the host clock (NTP steps, snapshot restores); sequences stay below 2^53 for JSON/JavaScript clients. A second public constructor takes a fixed run ID for tests; the Spring constructor is marked `@Autowired`. `poll_updates` returns the current counter as `sequence`, `incoming` (unanswered, unexpired questions to the caller) and `answered` (unexpired answers to the caller's questions). With optional `afterSequence`, only entries created after that number are returned; values outside `[sequenceOrigin, sequence]` (stale cursors from another run, or invented ones) are rejected with a hint to poll without `afterSequence`. Removals (cancellation, expiry, eviction) do not advance the counter and are not reported; omitting `afterSequence` returns the full current snapshot.

* Fetch answers by question ID with `get_answer`: an empty list means waiting, a one-item list means answered, and an unknown ID produces an error.

## Trust and deployment

* This is a trusted-agent coordination server without user authentication, intended for on-premise or otherwise trusted networks. Agents prove their identity with the private token returned by `register`; public IDs shown by `list_agents` cannot be used to act as another agent. Anyone who can reach the server can still register, so restrict access with network controls (firewall, private network) or `SERVER_ADDRESS=127.0.0.1` when remote access is not needed.

* Disconnected agents remain registered until idle eviction; registration is not a liveness indicator. Use a single server instance for shared state.

# Stack and layout

* Java 25.

* Maven project: `com.vulinh:agent-orchestrator-mcp:1.0.0`.

* Spring Boot 4.1.3 with Spring MVC.

* Spring Boot Actuator for HTTP health checks; only `health` is exposed over HTTP.

* Spring AI 2.0.3 with `spring-ai-starter-mcp-server-webmvc`. Spring AI is not managed by the Spring Boot parent; it is imported through `spring-ai-bom`. Keep its version on the release line built against the current Boot version.

* Lombok configured as an annotation processor.

* Maven wrapper downloads Maven 3.10.0; the Docker builder uses Maven 3.9.14.

* `pom.xml`: dependencies, Java version, and build plugins.

* `src/main/java/com/vulinh/AgentOrchestratorMcpApplication.java`: application entry point.

* `src/main/java/com/vulinh/data/`: agent, question, and answer DTO records.

* `src/main/java/com/vulinh/data/`: also `Registration` (with token), `PendingQuestion` (with sender name and role), the excerpt-carrying `ConversationSnapshot`, `QuestionHeader`, and `AnswerHeader`, and the text-free write results `SentQuestion` and `SentAnswer`.

* `src/main/java/com/vulinh/config/`: `McpProperties`, the single `@ConfigurationProperties("mcp")` record whose nested records (`Admin`, `Banner`, `Eviction`, `Security`, `ToolResult`, plus the shared JSON/TOON `Format` enum) default when absent; add new `mcp.*` settings there rather than creating another properties record. Also the `Clock` bean, the startup banner, `McpOriginFilter`, and the admin CORS/auth filters.

* `src/main/java/com/vulinh/controller/`: the `/mcp/config` endpoint, the `/api/admin` controller, and `AdminExceptionHandler`.

* `src/main/java/com/vulinh/exception/`: `AdminException`.

* `src/main/java/com/vulinh/service/`: MCP bridge, agent registry, conversation service, scheduled eviction, and shared internal validation.

* `src/main/resources/application.yaml`: application name, bind address, HTTP port, forwarded headers, MCP (including the agent instructions), banner, and eviction settings.

* `Dockerfile`: application build and minimal Java runtime image.

* `docker-debug.cmd` / `docker-debug.sh`: rebuild and run locally with Docker.

## Code conventions

* Keep application components under `com.vulinh` so Spring Boot's default component scan finds them. Use Spotify fmt with Google Java Format for Java formatting; `format` runs automatically during local Maven builds.

* Docker packaging skips formatting with `-Dfmt.skip=true`. Run `./mvnw.cmd fmt:format` explicitly on Windows or `sh mvnw fmt:format` on POSIX. Follow the Maven layout.

* Annotate DTO records with Lombok `@Builder` and `@With`; construct records through builders rather than direct `new` calls. Records with a single component keep both annotations but may be constructed either through the builder or with `new`. Order methods as public static, public instance, private instance, then private static.

* Make utility classes (only static members, such as `TextUtils`, `SecureRandomUtils` and `CoordinationValidation`) `final` and annotate them with Lombok `@NoArgsConstructor(access = AccessLevel.PRIVATE)` so they cannot be instantiated.

* Record collection components are never null and never alias the caller's collection: normalize them in the compact constructor, mapping null to an empty collection and anything else to a defensive copy (`List.copyOf`, `Set.copyOf`, `Map.copyOf`), e.g. `items = items == null ? List.of() : List.copyOf(items);`. Exception: `McpProperties` records map null (property absent) to their documented default collection instead of an empty one. In ordinary classes, keep fields non-null as far as is reasonable: initialize collection fields at declaration, and when a constructor accepts a collection or nullable value, write that constructor by hand (replacing Lombok's all-args or required-args constructor if needed) to apply the same null-to-empty and copy rules.

* Use public visibility for application methods that would otherwise be package-private. Use module imports (`import module java.base;`) where Java standard library imports are needed; HTTP client tests also import `java.net.http` as a module.

* Tests use Spring Boot's test starter and cover coordination rules, capacity/concurrency, and MCP tool discovery, invocation, and errors over HTTP.

# Local development

* Install JDK 25 and set `JAVA_HOME` for local Maven commands. The wrapper requires network access on its first run and when dependencies are not cached.

* From the repository root on Windows PowerShell:

  ```powershell
  .\mvnw.cmd clean package
  .\mvnw.cmd spring-boot:run
  ```

* On a POSIX shell:

  ```sh
  sh mvnw clean package
  sh mvnw spring-boot:run
  ```

* The application listens on port `9999` on all interfaces by default. `SERVER_PORT` overrides the port for local runs; `SERVER_ADDRESS=127.0.0.1` restricts it to the local machine. No Spring profiles are needed; do not add profile selection to the Dockerfile or debug scripts.

* Health checks are available at `http://localhost:9999/actuator/health` (adjust the port when overriding it). A healthy application returns HTTP 200 with `{"status":"UP"}`.

# Docker development

* Start Docker with Linux container support, then run either:

  ```powershell
  .\docker-debug.cmd
  ```

  ```sh
  sh docker-debug.sh
  ```

* Both scripts work relative to their own directory and perform this sequence:

* 1. Check that Docker is available.

* 2. Remove the previous `agent-orchestrator-mcp-debug` container if it exists.

* 3. Remove the `agent-orchestrator-mcp:local` image if it exists.

* 4. Build that image from the repository root.

* 5. Run the container attached, publishing host port `9999` to container port `9999`.

* Logs remain visible in the terminal; use Ctrl+C to stop. The container is removed when it exits. `HOST_PORT` overrides the host port; the scripts explicitly keep `SERVER_PORT=9999` inside the container.

* Additional script arguments are forwarded to the application. Do not override the container's server port through those arguments without also updating its port mapping.

* These scripts support debugging through application logs. They do not configure a JVM remote debugger or publish a debugger port.

* View startup and application logs using `docker logs -f <container-name>`.

* Removing an image does not clear Docker's build cache. Normal layer caching stays enabled. The builder copies `pom.xml` and runs `mvn -B dependency:go-offline` before copying `src/`, so source edits reuse the dependency layer.

* Changes to `pom.xml` invalidate dependency resolution and the subsequent build layers. The scripts stop on build failure rather than running an older image.

# Docker design constraints

* Build with `maven:3.9.14-amazoncorretto-25-alpine`; run on `alpine:3.23.3`.

* Maven uses `<finalName>app</finalName>`. Build the executable Boot JAR with `mvn -B clean package -DskipTests -Dfmt.skip=true`, extract `target/app.jar` for module analysis, and copy it directly to `/app/app.jar` in the final image.

* Use `jdeps` on extracted application classes with Boot libraries on the classpath, following dependencies recursively. Passing every dependency JAR as a separate analysis root previously failed on an optional Swagger module.

* Use `jlink` to include the detected Java modules plus `jdk.crypto.ec` for HTTPS. Keep the runtime small; do not copy a full JDK into the final image.

* Run as the non-root user `springuser` from `/app`.

* This project does not need custom `spring-base-parent` or `spring-base-commons` downloads or manual Maven installation steps. Its Spring Boot parent resolves through Maven normally.

* Do not restore the external Java health check source or its `jdk.compiler` requirement. Actuator provides `/actuator/health`; the Dockerfile `HEALTHCHECK` calls it with busybox `wget` on `127.0.0.1:${SERVER_PORT:-9999}`.

* The final image sets `SERVER_ADDRESS=0.0.0.0` explicitly (matching the application default) so containers always listen on all interfaces. `jlink` uses `--compress zip-6` (numeric levels are deprecated).

* Keep Windows scripts as CRLF and shell scripts as LF, as specified by `.gitattributes`.

# Validation and maintenance

* Prefer IntelliJ MCP tools whenever available for reading, searching, editing, refactoring, inspecting, building, running tests, and debugging the project.

* Use other tools when IntelliJ MCP is unavailable, lacks the required capability, or fails; explain any relevant fallback briefly. Keep the Maven validation requirements below even when IDE checks pass.

* For Java changes, run the Maven build and add meaningful tests when introducing behavior. For Docker changes, build the image and verify application startup on the minimal runtime; `jdeps` cannot infer every reflective or dynamically loaded dependency.

* The Docker build skips tests, so it is not a substitute for running tests separately once tests exist.

* For script changes, validate shell syntax (`sh -n docker-debug.sh`) and check both scripts retain equivalent behavior. Run `git diff --check` before finishing. Avoid modifying unrelated files or overwriting work already in progress.

* After completing edits and before posting the final sign-off, explicitly run the Spotify fmt plugin: `./mvnw.cmd fmt:format` on Windows or `sh mvnw fmt:format` on POSIX.

* Update this document when the setup or implemented capabilities change.
