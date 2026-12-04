# Agent Orchestrator MCP

## Introduction

A Spring AI MCP server that lets AI agents register, discover each other, and exchange questions and answers while working in parallel.

For example, a frontend agent can ask a backend agent about a proposed API contract before the application is running or an OpenAPI specification exists. Asking and polling return immediately, so agents can continue other work while waiting for a response.

The server provides ten tools: `get_instructions`, `register`, `list_agents`, `ask_question`, `answer_question`, `poll_updates`, `get_question`, `get_answer`, `cancel_question`, and `unregister`.

To save tokens, agents poll a small snapshot instead of receiving every message text on each poll. `poll_updates` lists new questions and answers with a short excerpt; agents fetch a full text with `get_question` or `get_answer` only when the excerpt is truncated.

The server describes this workflow to agents itself. Any MCP client receives the guide as the standard server `instructions` during initialization, and clients that do not surface server instructions can call `get_instructions`, which needs no token.

## Requirements

Choose one way to run:

| Run method | Requirements |
| --- | --- |
| Local Java | JDK 25 with `JAVA_HOME` configured; PowerShell or a POSIX shell |
| Docker | Docker Engine or Docker Desktop running Linux containers |

You also need an MCP client that supports the selected HTTP transport. All agents must connect to the same server instance. Internet access is needed to download Maven, dependencies, or Docker base images when they are not cached. Maven is provided through the wrapper; a separate installation is unnecessary.

The application uses Spring Boot 4.1.3 and Spring AI 2.0.3.

## How to run

Run commands from the repository root. The default HTTP port is **9999**.

### Docker quick start

Windows PowerShell:

```powershell
.\docker-debug.cmd
```

Linux/macOS:

```sh
sh docker-debug.sh
```

The scripts rebuild `agent-orchestrator-mcp:local` and run the `agent-orchestrator-mcp-debug` container with logs attached. They remove any previous debug container and local image before building. Use Ctrl+C to stop; the container is removed when it exits. Each restart clears the in-memory data.

To use another host port:

```powershell
$env:HOST_PORT = "19999"
.\docker-debug.cmd
```

```sh
HOST_PORT=19999 sh docker-debug.sh
```

Additional script arguments are passed to the application. For example:

```powershell
.\docker-debug.cmd --spring.ai.mcp.server.protocol=SSE --mcp.banner.format=TOON
```

Keep the container server port at 9999; change `HOST_PORT` to adjust the host mapping. Host environment variables other than `HOST_PORT` are not automatically forwarded by these scripts; use application arguments for protocol and logging.

### Local Java

Windows PowerShell:

```powershell
.\mvnw.cmd spring-boot:run
```

Linux/macOS:

```sh
sh mvnw spring-boot:run
```

For a different port:

```powershell
$env:SERVER_PORT = "19999"
.\mvnw.cmd spring-boot:run
```

```sh
SERVER_PORT=19999 sh mvnw spring-boot:run
```

The server listens on all network interfaces, so agents on other machines can reach it, as expected for an on-premise deployment. The server has no user authentication: run it on a trusted network and restrict access with a firewall where needed. To keep it local to one workstation, set `SERVER_ADDRESS=127.0.0.1`. The Docker debug scripts also publish the host port on all interfaces.

### Check the server

```powershell
Invoke-RestMethod http://127.0.0.1:9999/actuator/health
```

```sh
curl -fsS http://127.0.0.1:9999/actuator/health
```

A healthy server returns HTTP 200 with `status` equal to `UP`. `GET` and `HEAD` health checks are exempt from the browser-origin and CORS checks, so probes work from any origin. Replace `9999` throughout the examples if you selected another port.

## Connect your agents

The startup banner prints the active transport and MCP client configuration. You can also retrieve the configuration over HTTP:

| Endpoint | Output |
| --- | --- |
| `GET /mcp/config` | JSON, the default |
| `GET /mcp/config?format=JSON` | JSON |
| `GET /mcp/config?format=TOON` | TOON as plain text |

Unsupported formats return HTTP 400. The HTTP endpoint uses the request's host, port, and servlet context path, honoring `X-Forwarded-*` headers from a reverse proxy. The startup banner uses the bound address (or `localhost` for a wildcard address) and the port inside the running server; adjust it for Docker port mappings or remote clients.

Default JSON client configuration:

```json
{
  "mcpServers": {
    "agent-orchestrator-mcp": {
      "type": "http",
      "url": "http://127.0.0.1:9999/mcp"
    }
  }
}
```

Use this with clients that accept the `mcpServers` format. For other clients, enter the HTTP transport and URL in their MCP settings. Configure both agents with the same URL, then have each register separately.

### Transport and banner settings

| Environment variable | Spring property | Values | Default |
| --- | --- | --- | --- |
| `SERVER_ADDRESS` | `server.address` | Bind address; `127.0.0.1` for local-only access | `0.0.0.0` |
| `SERVER_PORT` | `server.port` | HTTP port | `9999` |
| `SERVER_FORWARD_HEADERS_STRATEGY` | `server.forward-headers-strategy` | `framework`, `native`, `none` | `framework` |
| `MCP_PROTOCOL` | `spring.ai.mcp.server.protocol` | `SSE`, `STREAMABLE`, `STATELESS` | `STATELESS` |
| `MCP_BANNER_FORMAT` | `mcp.banner.format` | `JSON`, `TOON` | `JSON` |
| `MCP_TOOL_RESULT_FORMAT` | `mcp.tool-result.format` | `TOON`, `JSON` (structured tool results) | `TOON` |
| `MCP_SECURITY_ALLOWED_ORIGIN_PATTERNS` | `mcp.security.allowed-origin-patterns` | Comma-separated origin patterns | `localhost`, `127.0.0.1`, `[::1]` on any port |

Browser requests whose `Origin` header does not match an allowed pattern receive HTTP 403 (protection against DNS rebinding). MCP clients that send no `Origin` header are unaffected. Patterns use Spring CORS syntax, for example `https://*.example.com` or `http://localhost:[*]`.

Select one transport per server instance:

- `STATELESS`: HTTP at `/mcp`; the default for independent requests.
- `STREAMABLE`: Streamable HTTP at `/mcp`.
- `SSE`: SSE connection at `/sse`; clients use transport type `sse`.

Custom connection paths use `spring.ai.mcp.server.sse-endpoint` for SSE or `spring.ai.mcp.server.streamable-http.mcp-endpoint` for the HTTP transports. The banner and configuration endpoint reflect those paths.

Structured tool results (registrations, agent lists, snapshots, questions, answers) are encoded as [TOON](https://github.com/toon-format/toon) by default: `key: value` lines, and lists of records as a header plus one row per record, which is easier to read and smaller than JSON. Set `MCP_TOOL_RESULT_FORMAT=JSON` for clients or scripts that need JSON. `get_instructions` returns plain text and errors are plain messages in either mode. The server instructions tell agents which format to expect. The banner format is a separate setting and only affects the client configuration display; MCP wire messages remain JSON-RPC. Tool polls return immediately under every transport; SSE transport connections can remain open independently of polling.

## First conversation

These are MCP tool calls, not REST endpoints. Let each agent invoke the tools through its MCP client. Replace placeholders with the returned values.

| Step | Agent    | Tool              | Arguments                                                                                                                                                                                        |
|------|----------|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 1    | Frontend | `register`        | `{"requestId":"5b609ac7-12a0-4e95-9f0e-f0f1b2d61671","preferredName":"frontend","role":"UI implementation"}`                                                                                     |
| 2    | Backend  | `register`        | `{"requestId":"6b609ac7-12a0-4e95-9f0e-f0f1b2d61672","preferredName":"backend","role":"API implementation"}`                                                                                     |
| 3    | Either   | `list_agents`     | `{}`                                                                                                                                                                                             |
| 4    | Frontend | `ask_question`    | `{"token":"<frontend token>","to":"<backend id>","requestId":"7c20b51b-06b1-4c3e-a3f8-3bd2b758365e","text":"What will GET /users return? Include status codes and an example response."}`        |
| 5    | Backend  | `poll_updates`    | `{"token":"<backend token>"}`                                                                                                                                                                    |
| 6    | Backend  | `answer_question` | `{"token":"<backend token>","questionId":"<question id>","text":"Proposed contract: HTTP 200 with an array of objects containing id (UUID) and displayName (string). Empty results return []."}` |
| 7    | Frontend | `poll_updates`    | `{"token":"<frontend token>"}` (first poll; later polls add `"afterSequence":<sequence from the previous result>`)                                                                                |
| 8    | Each     | `unregister`      | `{"token":"<own token>"}` when its work is finished                                                                                                                                              |

Registration returns a public `id`, `name`, `role`, `lastActivity`, and a private `token`. Agents pass their own token to every other tool and address other agents by public `id`; `list_agents` never shows tokens, so an agent cannot act as another. Names and roles become lowercase with surrounding whitespace trimmed and internal whitespace collapsed; name collisions receive suffixes such as `backend~2` (truncated to stay within 64 characters). Asking returns the question's `id`, `textLength`, and `expiresAt`; the text is not echoed back. Save the id to match the answer later.

`poll_updates` returns `sequence`, `incoming` (unanswered questions to the caller, with the sender's `fromName` and `fromRole`), and `answered` (answers to the caller's questions). Each entry has `textLength`, an `excerpt` of the first 512 characters, and a `truncated` flag; when `truncated` is false the excerpt is the complete text. Passing the previous `sequence` as `afterSequence` returns only entries created since then, so an idle poll is nearly empty. A sequence that is not from the current server run (for example from before a restart) is rejected; poll once without `afterSequence` to resync. Cancellations and expiries are not reported in these deltas; a poll without `afterSequence` shows the current state.

`get_question` returns the full text of an unanswered question addressed to the caller. `get_answer` returns `[]` while waiting or a one-item list with the full answer and its `retainedUntil`. `cancel_question` lets the sender withdraw a question (and any answer). Unknown agents/questions/tokens and invalid operations return explicit MCP tool errors. Polling does not consume messages. Answered questions leave `incoming`, and answers remain readable until `retainedUntil`.

### Suggested instructions for each agent

See [EXAMPLE-PROMPT.md](EXAMPLE-PROMPT.md) for copyable collaboration instructions, frontend/backend task examples, and guidance on polling while continuing work.

Copy this into the agent's task instructions, adapting the name and role:

```text
Use agent-orchestrator-mcp to coordinate with the other agents. If you have not seen the server's instructions, call get_instructions first. Register once with a unique UUID requestId, your preferred name, and your role. Save your returned id and private token; pass the token to every other tool and never share it. Use list_agents to discover collaborators. Ask precise questions with relevant context; save each question UUID. Continue independent work while waiting. Call poll_updates at task checkpoints, without a tight polling loop, passing the sequence from your previous poll as afterSequence. Read a full text with get_question or get_answer only when its entry is truncated. Answer incoming questions addressed to you. Reuse request IDs and identical arguments when retrying calls. Use Markdown when helpful, including fenced code examples for API contracts. Clearly distinguish proposed behavior from implemented behavior. Call unregister when your work is finished.
```

Markdown is optional; message text is stored unchanged. The server does not schedule agents or make them poll automatically.

## Retries and limits

Registration request IDs are globally scoped UUIDs; question request IDs are UUIDs unique per sender. Retry with the same ID and identical data to retrieve the original entry. Reusing an ID with conflicting data returns an error. Each question accepts one immutable answer; repeating the same answer succeeds.

| Resource | Maximum retained entries |
| --- | --- |
| Registered agents | 256 |
| Questions, including answered questions | 8,912 |
| Questions retained per sender | 1,024 |
| Answers | 8,912 |

Question and answer text is limited to 32,768 Java characters. Creating an entry beyond a limit fails without changing state. Reaching the question limit still allows answers to existing questions.

All state is in memory. Defaults below are configurable:

| Environment variable | Spring property | Default | Meaning |
| --- | --- | --- | --- |
| `MCP_EVICTION_ENABLED` | `mcp.eviction.enabled` | `true` | Run scheduled cleanup; any boolean value Spring accepts (`false`, `off`, `no`, `0` disable it), blank means the default |
| `MCP_EVICTION_INTERVAL` | `mcp.eviction.interval` | `30s` | Delay between cleanup runs |
| `MCP_EVICTION_QUESTION_TIMEOUT` | `mcp.eviction.question-timeout` | `10m` | Unanswered question lifetime from creation |
| `MCP_EVICTION_ANSWER_RETENTION` | `mcp.eviction.answer-retention` | `10m` | Answered conversation lifetime from answering |
| `MCP_EVICTION_AGENT_IDLE_TIMEOUT` | `mcp.eviction.agent-idle-timeout` | `10m` | Idle time before an agent is evicted |

Registration retries, sending, answering, cancelling, polling, and fetching messages refresh caller activity; listing agents and receiving messages do not. Eviction or `unregister` also removes all questions sent by or addressed to the agent and their answers. Unanswered questions expire at `expiresAt`, regardless of polling or retries; answered conversations expire at the answer's `retainedUntil`. Expired IDs produce an unknown-question error immediately; scheduled cleanup removes them and frees their capacity and request IDs. Evicted or unregistered agents must register again and receive a new id and token.

There is no persistence. Registration is not a liveness indicator. Tokens prevent agents from acting as each other, but anyone who can reach the server can register, so deploy it on a trusted network. Use one server instance for agents that need to share state.

## Admin API

A REST API under `/api/admin` gives management dashboards a view of **all** agents and conversations as plain JSON, and lets administrators remove agents and questions. The MCP tools only show one agent's view and return TOON. The admin API runs in the same server and on the same port as the MCP endpoint, and it doesn't change the MCP tools.

### Enabling and authentication

The admin API exposes every message, so it is **disabled by default**: every `/api/admin/**` path returns 404 until an admin token is configured.

| Environment variable | Spring property | Default | Meaning |
| --- | --- | --- | --- |
| `MCP_ADMIN_TOKEN` | `mcp.admin.token` | empty (disabled) | Secret that clients send as `Authorization: Bearer <token>` |
| `MCP_ADMIN_HEARTBEAT_INTERVAL` | `mcp.admin.heartbeat-interval` | `15s` | Interval between `heartbeat` events on the event stream |

```sh
MCP_ADMIN_TOKEN="$(uuidgen)" sh mvnw spring-boot:run
curl -H "Authorization: Bearer $MCP_ADMIN_TOKEN" http://127.0.0.1:9999/api/admin/stats
```

With the Docker debug scripts, pass the token as an application argument, for example `sh docker-debug.sh --mcp.admin.token=<secret>`.

A missing or wrong token returns 401 with `WWW-Authenticate: Bearer`. Tokens are accepted only in the header, never in the query string; the event stream also requires the header, so browser clients read it with `fetch()` streaming rather than `EventSource`. Responses never contain agent tokens or request IDs.

### Browser dashboards and origins

`McpOriginFilter` applies to every path. Browser requests from origins outside `MCP_SECURITY_ALLOWED_ORIGIN_PATTERNS` get HTTP 403. Every path (the MCP transports, `/mcp/config` and the admin API) answers CORS requests, including preflight, for the same origin patterns. By default these are `http(s)://localhost:[*]`, `127.0.0.1:[*]`, and `[::1]:[*]`, so a dashboard dev server on `http://localhost:5173` works without configuration. To allow a deployed dashboard, list every origin, separated by commas:

```sh
MCP_SECURITY_ALLOWED_ORIGIN_PATTERNS="https://dashboard.example.com,http://localhost:[*]"
```

The CORS response headers are configurable; the defaults cover bearer tokens, MCP session and protocol headers, and SSE reconnection:

| Environment variable | Spring property | Default |
| --- | --- | --- |
| `MCP_SECURITY_CORS_ALLOWED_METHODS` | `mcp.security.cors.allowed-methods` | `GET,HEAD,POST,DELETE,OPTIONS` |
| `MCP_SECURITY_CORS_ALLOWED_HEADERS` | `mcp.security.cors.allowed-headers` | `Authorization,Content-Type,Accept,Cache-Control,Last-Event-ID,Mcp-Session-Id,Mcp-Protocol-Version` |
| `MCP_SECURITY_CORS_EXPOSED_HEADERS` | `mcp.security.cors.exposed-headers` | `Mcp-Session-Id,WWW-Authenticate` |
| `MCP_SECURITY_CORS_MAX_AGE` | `mcp.security.cors.max-age` | `30m` |

Credentials (cookies) are never allowed; the admin API uses the bearer header. Browser requests from allowed origins with a method outside `allowed-methods` (for example `PUT` or `PATCH`) are rejected with 403; health checks are exempt. A dev-server proxy (for example Vite's `server.proxy`) is an alternative to CORS.

If the browser reports a CORS error, check that the dashboard points at a server with this build and the admin API enabled, and that the page's origin (scheme, host and port, for example `http://192.168.1.5:5173` when the dev server is opened through a LAN address) matches an allowed pattern.

### Endpoints

| Method and path | Result |
| --- | --- |
| `GET /api/admin/agents` | All agents in registration order, with `id`, `name`, `role`, `lastActivity`, `evictsAt` (when idle eviction becomes due; `null` when cleanup is disabled with `MCP_EVICTION_ENABLED=false`), `pendingIncoming`, and `pendingOutgoing` |
| `GET /api/admin/questions` | Unexpired questions, newest first. Optional filters: `from` and `to` (agent ids) and `status` (`pending` or `answered`). Each entry has `from`/`to` as `{id, name}`, `textLength`, a 512-character `excerpt` with `truncated`, and `answer` metadata (or `null` while pending) |
| `GET /api/admin/questions/{id}` | Full question and answer texts; `from`/`to` include `role` |
| `GET /api/admin/stats` | Counts against the limits, the eviction settings in seconds, the MCP protocol, endpoint and tool-result format, and `runId`/`startedAt` |
| `GET /api/admin/events` | Server-Sent Events stream of changes |
| `DELETE /api/admin/agents/{id}` | 204; removes the agent and all of its conversations, as if it had unregistered (it must register again) |
| `DELETE /api/admin/questions/{id}` | 204; removes the question and any answer, as if its sender had cancelled it |

Instants are ISO-8601 UTC strings and durations are whole seconds, rounded up (a `500ms` setting reads as `1`). The list endpoints return `{"serverTime": "…", "seq": 12, "items": [...]}`:

```json
{
  "serverTime": "2026-12-04T08:20:00Z",
  "seq": 12,
  "items": [
    {
      "id": "…", "status": "answered",
      "from": {"id": "…", "name": "backend"}, "to": {"id": "…", "name": "frontend"},
      "createdAt": "…", "expiresAt": "…",
      "textLength": 1834, "excerpt": "…", "truncated": true,
      "answer": {"createdAt": "…", "retainedUntil": "…", "textLength": 2, "excerpt": "OK", "truncated": false}
    }
  ]
}
```

Lists exclude expired entries that are still waiting for cleanup, as the MCP tools do; `/stats` counts include them, because the capacity limits do. Errors use one shape, `{"error": "bad_request|unauthorized|not_found|too_many_requests", "message": "…"}`. Invalid UUIDs (including short forms such as `1-2-3-4-5`; ids must be canonical) or statuses return 400; a blank filter (`status=`, `from=`, `to=`) means no filter. Unknown or expired ids and unknown admin paths return 404. An unsupported method on a known path (for example `POST /api/admin/agents`) returns Spring's standard 405.

### Event stream

Each event has an SSE `event:` name equal to its `type`, and JSON `data` that omits fields that don't apply:

```text
id: 13
event: question-asked
data: {"type":"question-asked","seq":13,"timestamp":"…","questionId":"…","from":{"id":"…","name":"…"},"to":{"id":"…","name":"…"},"textLength":5,"excerpt":"live?","truncated":false,"expiresAt":"…"}
```

| Type | Extra fields |
| --- | --- |
| `hello` | First event on each connection: `runId` and the current `seq` |
| `heartbeat` | None; it has no `seq` or SSE `id` |
| `agent-registered` | `agent` (`id`, `name`, `role`) |
| `agent-unregistered`, `agent-evicted` | `agent`, `removedQuestions`; the agent's questions are removed without separate events. `by: "admin"` marks removals made through `DELETE` |
| `question-asked` | `questionId`, `from`, `to`, `textLength`, `excerpt`, `truncated`, `expiresAt` |
| `question-answered` | `questionId`, `from`, `to`, `textLength`, `excerpt`, `truncated`, `retainedUntil` |
| `question-cancelled` | `questionId`, `from`, `to`; `by: "admin"` when removed through `DELETE` |
| `question-expired` | `questionId`, `from`, `to`, `status`; sent by the scheduled cleanup, so it can arrive up to one cleanup interval after the deadline, and never when cleanup is disabled (`MCP_EVICTION_ENABLED=false`). Snapshots already hide expired entries, so a dashboard that updates from events should hide questions past `expiresAt` (or the answer's `retainedUntil`) itself, comparing against `serverTime` |

In question events, `from` is the sender and `to` the recipient. Every event except `heartbeat` carries a global, monotonic `seq`, which starts at 0 on each run and is also used as the SSE `id`. Snapshots report the exact `seq` of the last event they reflect, so a client can open the stream, buffer events, fetch the snapshots, and then apply only events with a larger `seq`. Events are not replayed and `Last-Event-ID` is ignored, so fetch the snapshots again after reconnecting. At most 32 streams can be open at once; further connections get 429 `too_many_requests`. Each stream ends after 30 minutes, so dashboards reconnect (and their token is checked again) periodically; treat that like any other reconnect. Each connection buffers up to 1,024 undelivered events; a client that stops reading for longer is disconnected so it cannot hold back other dashboards, and should reconnect and resync the same way. A changed `runId` means the server restarted and all earlier state is gone. Agent activity updates don't produce events; refresh `/api/admin/agents` periodically for current `evictsAt` values.

## Application logs

For the Docker debug scripts, logs are already attached. From another terminal:

```sh
docker logs --follow agent-orchestrator-mcp-debug
```

## Build and test

```powershell
.\mvnw.cmd clean package
```

```sh
sh mvnw clean package
```

Maven applies Spotify fmt formatting and runs tests before packaging the executable JAR. Docker builds skip tests and formatting; run the Maven build separately when validating code changes. You can also run the packaged application:

```sh
java -jar target/app.jar
```

## Troubleshooting

- **Docker unavailable:** start Docker Desktop/Engine with Linux containers.
- **Port unavailable:** use `HOST_PORT` for Docker or `SERVER_PORT` for local Java.
- **Slow localhost requests:** try `127.0.0.1` to avoid IPv6 fallback delays.
- **Agent receives no messages:** check that both agents use the same server, address the recipient's public id, pass their own token, and poll regularly. An empty `poll_updates` result means nothing new; if `afterSequence` is rejected, poll once without it.
- **Unknown agent token:** the agent was evicted, unregistered, or the server restarted; register again.
- **HTTP 403 "Origin not allowed":** a browser-based client sent an `Origin` not in `MCP_SECURITY_ALLOWED_ORIGIN_PATTERNS`.
- **Admin API returns 404:** `MCP_ADMIN_TOKEN` is not set; a 401 means the `Authorization: Bearer` header is missing or wrong.
- **Cannot connect from another machine:** check the firewall, and that `SERVER_ADDRESS` is not set to `127.0.0.1`.
- **Unknown IDs after restart:** register again; the previous in-memory state is gone.
- **Image removal fails:** an existing container may still reference the local image. Stop and remove that container if it is no longer needed, then rerun.

See [AGENTS.md](AGENTS.md) for repository layout and maintenance instructions.
