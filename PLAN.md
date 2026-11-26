# Open-source HTTP Client for IntelliJ IDEA

## Goal

Build an independently implemented, open-source IntelliJ Platform plugin that lets users create, edit, and run `.http` and `.rest` files without an Ultimate subscription.

Treat the supplied HTTP Client feature notes as a reference backlog, not a promise of complete JetBrains HTTP Client compatibility. Start with reliable HTTP execution, then add editor assistance, scripting, and advanced protocols. Publish a supported-syntax document with each release.

## Repository and assumptions

- The repository contains an initial HTTP-file runner; it remains a limited early implementation, not the v0.1 user journey.
- Local tools include Java 21.0.3. Use the pinned Gradle wrapper, not system Gradle.
- Target product and baseline: IntelliJ IDEA Community Edition 2024.3.5, build line `IC-243`; `since-build` is `243`.
- Build stack: Gradle 8.14.3, IntelliJ Platform Gradle Plugin 2.10.5, Kotlin 2.0.21 targeting Java 21, and OkHttp 4.12.0.
- The Apache-2.0 license remains subject to maintainer approval and dependency-license review.
- Independence: do not copy JetBrains implementation code, artwork, documentation, or proprietary libraries. Write original documentation and test fixtures.

### Compatibility spike status

- Implemented `.http`/`.rest` file registration, a line lexer, request PSI grouping, and source-range tests.
- The initial hard-coded `Tools` request/cancel actions were smoke-tested successfully by the user, then replaced by the file runner.
- `./gradlew test buildPlugin` passes; the package includes OkHttp runtime dependencies. Plugin Verifier reports compatibility with `IC-243.26053.27`.
- The sandbox launched IDEA Community 2024.3.5 without plugin startup errors. The user smoke-tested Run HTTP Request Under Caret; Run All still needs an interactive test.
- The PSI lexer/parser remains a separator and grouping bridge; request parsing lives in the separate core package.

## First release: the complete user journey

A user installs the plugin in a clean, free IDEA installation, creates `requests.http`, selects an environment, clicks a gutter Run icon, and sees the response without leaving the IDE.

### Included in v0.1

- Files: `.http` and `.rest`, multiple requests separated by `###`, optional request names, and comments in supported positions.
- Requests: common HTTP methods, custom valid method tokens, URLs, headers, optional `HTTP/1.1`, and inline text/JSON bodies.
- Variables: file-level `@name = value`, `{{name}}` interpolation, and public/private environment JSON files.
- Execution: Run Request, Run All in File, cancellation, timeouts, and actionable parse/network errors.
- Networking: HTTPS verification enabled by default, explicit redirect policy, Basic/Bearer authorization through headers, and a tested path for IDE proxy settings.
- Editor: basic highlighting, parse diagnostics, request-name display, gutter actions, and New HTTP Request File.
- Results: dedicated HTTP Client tool window with status, duration, headers, and a bounded text response preview; binary responses can be saved.
- Safety: no automatic execution, no implicit scripting, no source-file modification, and no durable request/response history by default.
- Distribution: installable plugin ZIP, reproducible build, license, usage guide, compatibility matrix, and CI checks.

### Explicitly excluded from v0.1

Scripts, cookie persistence, request imports, output redirects, cURL/Postman conversion, OpenAPI integration, WebSocket, gRPC, GraphQL shorthand, strict HTTP/2 controls, and native Services integration.

Unsupported executable syntax must produce a diagnostic and block the affected request. Never silently send a different request, execute a handler as body text, or skip a directive during Run All.

## Architecture

Keep parsing and networking independent from the IDE so that behavior can be tested without launching IntelliJ.

| Module | Responsibility | Dependency boundary |
| --- | --- | --- |
| `http-core` | Syntax model, parsing, variable resolution, validation | No IntelliJ APIs |
| `http-engine` | Execution plans, transport, cancellation, response limits | Depends on core; no IntelliJ APIs |
| `intellij-plugin` | Language integration, actions, settings, results UI | Depends on core and engine; public platform APIs only |

Add a separate scripting module only when that phase starts. Avoid a generalized protocol framework until a second transport actually needs one.

### Parser and language model

Use a stateful lexer and structured parser, not request splitting with regular expressions. Maintain one syntax definition and shared parser behavior; expose ranges and tokens to a thin PSI adapter for IntelliJ editor features. Prove this bridge in the first spike before investing in the full grammar.

Represent files, requests, headers, bodies, variables, directives, and later script blocks with source ranges. Preserve raw body bytes/line endings where required and preserve duplicate headers. Recover at valid request boundaries so one incomplete request does not break highlighting for the rest of the file.

Define supported comment positions, naming syntax, and separator rules explicitly. Do not treat every `#`, `//`, `###`, `<`, or `>` inside bodies, strings, or scripts as structural syntax. Add fixtures for ambiguous cases before expanding the grammar.

### Request execution

Use a pipeline:

`document snapshot → parse → select requests → resolve environment → validate → execute → render`

Later extend it with pre-request scripts before final resolution and response handlers after receiving a response.

- Snapshot the current editor document, including unsaved changes; do not execute stale disk contents.
- Resolve every selected request's static syntax before Run All starts. Reject malformed or unsupported syntax before any network traffic.
- Run All executes requests sequentially in file order. Default to stopping on parse, resolution, transport, or later assertion failures; show failed, cancelled, and not-run items distinctly.
- Treat HTTP 4xx/5xx as received responses, not transport exceptions. Add configurable status-based failure rules later.
- Resolve runtime variables immediately before each request so later requests can consume earlier script results when scripting arrives.
- Execute networking and disk work off the event dispatch thread. Tie tasks to project disposal and propagate Stop to active calls and body reads.
- Define connect, read, and overall deadlines; distinguish timeout from cancellation.
- Bound preview size, total downloaded bytes, decompression expansion, and concurrent executions. Stream large responses rather than buffering them fully.
- Never automatically retry non-idempotent requests. Make redirect behavior explicit and prevent credential forwarding across origins.

### Transport choice

Evaluate OkHttp as the default transport during the spike: it offers a JVM-native API, custom methods, cancellation, streaming, and later WebSocket support. Keep its implementation behind a small transport interface.

Before committing, test dependency packaging, IDE proxy/PAC/authentication integration, certificate trust, repeated headers, decompression, and HTTP version behavior. Do not assume OkHttp automatically inherits IntelliJ proxy or trust settings. Compare JDK HttpClient only if the spike exposes a material mismatch; record the decision rather than maintaining two backends.

Default HTTP/2 negotiation is not equivalent to enforcing HTTP/2 or supporting cleartext prior knowledge. Advertise only behaviors verified by tests.

### Variables and environments

- Discover `http-client.env.json` and `http-client.private.env.json` from the request directory upward to the project root. Use the nearest file of each kind; do not silently merge every ancestor.
- Resolve paths from the request file, with a documented project-root fallback for scratch files once supported.
- Use deterministic precedence: future per-run overrides > request-local script values > file variables > selected private environment > selected public environment > future session globals.
- Private environment keys override public keys for the same selected environment. Missing environments, malformed JSON, unresolved variables, and substitution cycles produce source-linked errors.
- Freeze environment inputs for each execution. Reset selected-environment state if its file or entry disappears rather than using cached values.
- Define string conversion, nested references, escaping, and missing-value behavior in fixtures. Reject CR/LF injection into substituted header values.
- Keep private values out of logs, completion previews, exception text, and exported run configurations. Use PasswordSafe for plugin-managed secrets.
- Add dynamic values such as UUIDs and timestamps later, evaluated once per defined execution scope.

### IDE integration

Use public extension points for the language/file type, lexer/parser/PSI adapter, syntax highlighter, diagnostics, completion, gutter markers, actions, tool window, settings, and later run configurations.

Do not depend on the bundled proprietary HTTP Client, Spring support, Endpoints tool window, or commercial JavaScript assistance. Use a dedicated tool window first; explore public Services APIs only after the core flow works.

Test `.http`/`.rest` ownership when another HTTP plugin is installed. Document how users choose the file association; do not overwrite an existing association silently.

## Phased implementation

### P0 — Compatibility and execution spike

**Deliver:** a minimal plugin that installs in the target free IDE and sends one hard-coded request to a local test server from a background task.

1. Choose the oldest supported IDE build, Kotlin/JVM versions, Gradle wrapper, and IntelliJ Platform Gradle Plugin version.
2. Create the module skeleton, original plugin identity, plugin descriptor, license, and CI skeleton.
3. Verify that required extension points exist without proprietary plugins enabled.
4. Prove parser-to-PSI integration using a two-request fixture and source ranges.
5. Test transport cancellation, IDE proxy behavior, TLS trust, dependency conflicts, and file-type coexistence.
6. Record decisions and unresolved compatibility gaps before expanding scope.

**Exit:** plugin ZIP installs and runs in a clean Community/free sandbox; no proprietary dependencies; the transport and parser approach have executable tests.

### P1 — v0.1: useful HTTP runner

**Deliver:** the first-release user journey described above.

1. Build parser fixtures for separators, names, methods, headers, bodies, comments, and malformed input.
2. Add variables, environment selection, strict resolution, and diagnostics.
3. Add request execution, Run All, cancellation, redirect policy, response limits, and proxy integration.
4. Add gutter actions, basic highlighting, New File action, and results tool window.
5. Add original example files and document unsupported syntax and security defaults.
6. Package and manually exercise the plugin in the target free IDE.

**Current progress:** A separate request parser selects by caret and handles absolute HTTP(S) URLs, names, repeated headers, optional HTTP/1.1, inline bodies, and file-level variables. The resolver supports recursive file/environment substitution, strict unresolved/cycle checks, and header line-break protection. A project-scoped environment loader reads nearest public/private scalar JSON files; the run actions prompt for an environment when available. Run All parses and resolves every request before sending, executes sequentially, and stops on cancellation or transport/preparation failure. Parser, local-server ordering, cancellation, variable resolution, environment-file precedence, and no-traffic preflight tests pass. The user smoke-tested environment selection and variables. Gutter Run markers for parseable requests and editor diagnostics for request parse errors and duplicate file variables are implemented; the user confirmed the gutter icon works. A remembered per-request-file environment selection, a Tools action to change it, and a gutter popup with “Run Request” and “Run Request in a different environment” are implemented; the different-environment choice is one-off and does not change the saved selection. These flows and diagnostics still need interactive sandbox verification. Automated tests, packaging, and Plugin Verifier pass. Proxy integration remains.

**Exit:** two requests execute in order from an unsaved `.http` document; environment switching changes the target; Stop cancels the active request and prevents remaining requests; bodies remain intact; secrets stay out of diagnostics; source files remain unchanged.

### P2 — v0.2: everyday workflow and editor assistance

**Deliver:** a practical alternative for day-to-day REST development.

- Editor: method/header/host/variable completion, folding, Structure view, header documentation, templates, and formatting that preserves body/script contents.
- Navigation: scratch-file creation, move-request refactoring, URL-to-request intention, and safe GET-only Open in Browser action.
- Configuration: temporary/permanent run configurations, stable request selection, and custom-method settings if needed. Detect ambiguous or deleted request targets instead of executing the next request accidentally.
- Responses: JSON/XML views, binary save/open, response comparison, and optional bounded history with clear/delete controls.
- Storage: configurable history count/size limits, atomic metadata writes, orphan cleanup, private-file Git warnings, and request/response redaction settings.
- Cookies: project/environment isolation, matching and expiry rules, optional persistence, clear action, explicit Cookie-header precedence, and `@no-cookie-jar` behavior.
- Files: external request bodies, multipart upload, and `>>`/`>>!` output redirects with project-trust and overwrite checks.
- Tags: `@no-log` excludes durable history and response retention; explicit output export remains a separate user-authorized action.

**Exit:** history eviction removes associated files, clearing history/cookies leaves no plugin-owned residual data, environment switching does not reuse another environment's cookies, and closing the project cancels work and releases UI/listeners.

### P3 — v0.3: scripts, assertions, and chained requests

**Deliver:** pre-request and response-handler scripts with a documented subset of the referenced API.

- Runtime: evaluate an embeddable JavaScript engine for licensing, packaging, ECMAScript support, interruption, and host-access controls. Run scripts in a separately terminable process if safe interruption/isolation cannot be established in-process.
- Trust: require trusted projects and explicit consent before scripts execute. No unrestricted Java access, filesystem access, module fetching, or environment-variable access.
- Limits: bound runtime, output, and memory; cancellation terminates scripts as well as requests. Do not describe host-access restrictions alone as a complete security sandbox.
- API: implement `client.log`, `client.test`, `client.assert`, session globals, request-local variables, and a response object. Specify global scope, lifetime, clearing, and environment isolation.
- Sources: support inline and external scripts, then local ES modules and common blocks. Restrict imports to authorized project paths and detect cycles.
- Results: show logs/assertions with source navigation; distinguish script failure from request failure; define whether failed handlers commit variable changes.
- Queries: add JSONPath and safe XPath with external entity resolution disabled.
- Composition: add `import`, `run`, named requests, variable overrides, cycle detection, and explicit execution ordering.

**Exit:** an authentication response supplies a variable to the next request; assertion failures follow the documented stop policy; infinite loops can be terminated; untrusted files cannot execute scripts; imports cannot escape authorized roots.

### P4 — v0.4: interoperability and API-aware assistance

**Deliver:** conversion and specification workflows without commercial IDE dependencies.

- cURL import/export: support a documented option subset with a command-line tokenizer, never a shell invocation. Report unsupported options instead of discarding them. Require confirmation before exporting resolved secrets.
- Postman import: select supported collection/environment versions, preserve folder/request names and variables, preview outputs, and warn about unsupported authentication or scripts. Never silently drop behavior.
- OpenAPI support: parse local specifications independently, generate requests, and complete paths/parameters. Add remote specifications only with explicit fetch consent and caching rules.
- Injection: enable JSON/XML and other body languages only where the required language support exists in the target free IDE; degrade gracefully when unavailable.
- Refactoring: add endpoint rename only after reference resolution and preview semantics are reliable. Keep framework-specific endpoint discovery outside the core plugin.

**Exit:** conversions preserve supported request semantics in fixture tests; unsupported constructs are visible; local OpenAPI generation works in a clean free IDE without proprietary plugins.

### P5 — advanced networking and protocols

**Deliver:** separately scoped capabilities, each with its own syntax contract and tests.

- HTTP/2: negotiated/enforced version modes and prior knowledge only where the selected transport supports them correctly.
- TLS: private-environment certificate configuration, P12/PEM/DER support as validated, PasswordSafe passphrases, and explicit per-environment verification overrides with prominent warnings. Never change JVM-wide trust settings.
- Streaming: SSE/NDJSON with incremental decoding, backpressure, bounded event retention, per-event handlers, and reliable Stop behavior.
- GraphQL: HTTP query/mutation shorthand and variables first; subscriptions later with an explicitly selected WebSocket subprotocol.
- WebSocket: connection lifecycle, `===` messages, `wait-for-server`, interactive send, bounded message history, and cancellation.
- gRPC: unary/server-streaming calls, descriptors/reflection, metadata, and TLS. Keep protobuf tooling optional and verify any plugin dependency is available in the target free IDE.
- UI: consider native Services integration and richer image/PDF/HTML previews only through available public APIs. Render HTML inertly with scripts and remote fetches disabled.

**Exit:** each enabled protocol has deterministic local-server tests for success, failure, timeout, cancellation, and project disposal. Unsupported protocol syntax remains non-executable until its implementation ships.

## Security and data lifecycle

- Execution requires a user action; opening a file never triggers requests, imports with side effects, or scripts.
- Network defaults verify certificates, constrain redirects, and avoid forwarding Authorization/Cookie headers to a different origin.
- Sensitive inputs include private environments, auth headers, query parameters, cookies, script logs, and response bodies. Header masking alone is not sufficient redaction.
- Durable request/response capture is opt-in. Store plugin-owned data in a namespaced cache or explicit configured directory, not in JetBrains' `.idea/httpRequests` namespace.
- Stored responses may contain unknown secrets; warn users before enabling retention or sharing exports. `@no-log` is an exclusion, not a redaction algorithm.
- File operations resolve symlinks, validate destinations, protect against path traversal, and prompt before writing outside authorized directories or overwriting files.
- Resource disposal cancels active tasks, closes streams/connections/editors, removes listeners, and clears ephemeral buffers/state according to documented lifetimes.
- Telemetry is absent by default. Keep credentials and resolved requests out of crash/debug logs.

## Verification strategy

Use local deterministic servers and generated test certificates; public internet services are not test dependencies.

| Layer | Required checks |
| --- | --- |
| Parser | LF/CRLF, Unicode, raw bodies, duplicate headers, malformed input, incomplete edits, supported/unsupported directives, separators inside bodies/scripts |
| Variables | Precedence, discovery boundaries, private overrides, unresolved names, cycles, escaping, header injection, deleted/changed environments |
| Transport | Methods, query encoding, body bytes, redirects, credential boundaries, proxy/auth, TLS, compression, binaries, deadlines, cancellation, size limits |
| IDE | Unsaved documents, caret selection, gutter placement, file associations, completion, tool-window updates, disposal, clean free-IDE installation |
| State | Sequential ordering, double execution, stop/not-run states, failure policy, later history eviction, cookie isolation, globals reset, orphan cleanup |
| Compatibility | Build/test against the minimum supported IDE and latest supported stable IDE; run IntelliJ Plugin Verifier; check forbidden/proprietary dependencies |
| Security | No secret leakage, no automatic execution, safe output paths, inert previews, later script isolation and untrusted-project restrictions |

Every release requires unit/integration tests, plugin descriptor/package validation, Plugin Verifier results, and a manual sandbox walkthrough. Check UI responsiveness and memory behavior with large/slow responses. Record tested IDE versions and known limitations in release notes.

## Delivery order and decisions

Implement P0, then P1. Publish v0.1 before tackling scripts or additional protocols. Reprioritize later phases from actual usage rather than treating reference-feature parity as the initial milestone.

Decisions to confirm before implementation:

1. Plugin name, ID, repository location, and Apache-2.0 license.
2. Oldest supported IDEA version and whether other IntelliJ-based IDEs are in scope.
3. Whether the proposed v0.1 subset is sufficient or a later feature is essential for launch.
4. Desired syntax-compatibility level: documented subset or a larger JetBrains-compatible contract.

Next task: smoke-test the two gutter menu options and environment persistence in the sandbox, then implement and test IDE proxy integration.
