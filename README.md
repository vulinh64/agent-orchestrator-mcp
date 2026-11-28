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

A healthy server returns HTTP 200 with `status` equal to `UP`. Replace `9999` throughout the examples if you selected another port.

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
| `MCP_EVICTION_ENABLED` | `mcp.eviction.enabled` | `true` | Run scheduled cleanup |
| `MCP_EVICTION_INTERVAL` | `mcp.eviction.interval` | `30s` | Delay between cleanup runs |
| `MCP_EVICTION_QUESTION_TIMEOUT` | `mcp.eviction.question-timeout` | `10m` | Unanswered question lifetime from creation |
| `MCP_EVICTION_ANSWER_RETENTION` | `mcp.eviction.answer-retention` | `10m` | Answered conversation lifetime from answering |
| `MCP_EVICTION_AGENT_IDLE_TIMEOUT` | `mcp.eviction.agent-idle-timeout` | `10m` | Idle time before an agent is evicted |

Registration retries, sending, answering, cancelling, polling, and fetching messages refresh caller activity; listing agents and receiving messages do not. Eviction or `unregister` also removes all questions sent by or addressed to the agent and their answers. Unanswered questions expire at `expiresAt`, regardless of polling or retries; answered conversations expire at the answer's `retainedUntil`. Expired IDs produce an unknown-question error immediately; scheduled cleanup removes them and frees their capacity and request IDs. Evicted or unregistered agents must register again and receive a new id and token.

There is no persistence. Registration is not a liveness indicator. Tokens prevent agents from acting as each other, but anyone who can reach the server can register, so deploy it on a trusted network. Use one server instance for agents that need to share state.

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
- **Cannot connect from another machine:** check the firewall, and that `SERVER_ADDRESS` is not set to `127.0.0.1`.
- **Unknown IDs after restart:** register again; the previous in-memory state is gone.
- **Image removal fails:** an existing container may still reference the local image. Stop and remove that container if it is no longer needed, then rerun.

See [AGENTS.md](AGENTS.md) for repository layout and maintenance instructions.
