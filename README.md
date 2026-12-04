# Open HTTP Client

An independent IntelliJ Platform plugin for running a limited subset of `.http` and `.rest` requests in IntelliJ IDEA Community Edition.

## Build and install

- IntelliJ IDEA Community Edition 2024.3.5 (`IC-243`)
- JDK 21
- Gradle wrapper 8.14.3
- Kotlin 2.0.21
- IntelliJ Platform Gradle Plugin 2.10.5
- OkHttp 4.12.0
- Gson 2.11.0
- SnakeYAML 2.3

### Build and verify

From the project root, run the tests, package the plugin, and verify compatibility with the target IDE:

```bash
./gradlew test buildPlugin verifyPlugin
```

To package only, run `./gradlew buildPlugin`. The plugin ZIP is written to `build/distributions`; for the current version it is `build/distributions/http-client-ij-0.1.0-SNAPSHOT.zip`.

### Install in IntelliJ IDEA Community Edition

1. Build the ZIP with `./gradlew buildPlugin`.
2. In IntelliJ IDEA Community Edition, open **Settings | Plugins** (macOS: **IntelliJ IDEA | Settings | Plugins**).
3. Open the Plugins gear menu and select **Install Plugin from Disk...**.
4. Select the ZIP from `build/distributions` and confirm.
5. Restart the IDE when prompted.

To launch a separate sandbox IDE with the plugin enabled instead of installing it into your IDE, run `./gradlew runIde`.

## Run a request

Open a `.http` or `.rest` file to run its requests.

### Run the request at the caret

Place the caret anywhere within a request and choose **Tools | Run HTTP Request Under Caret**. You can also click the request's gutter icon and choose:

- **Run Request** — use the saved environment, or select one to remember if none is saved.
- **Run Request in a different environment** — select an environment for this run only; the saved choice remains unchanged.

### Run all requests in the file

Choose **Tools | Run All HTTP Requests in File**. The plugin validates file syntax, response references, and statically available variables before sending anything, then runs requests sequentially. Variables created by response handlers are resolved immediately before their dependent request is sent. It stops on cancellation or a transport/preparation error. Assertion failures, failed response-handler tests, and response-handler script errors are reported without preventing later requests from running. HTTP error statuses are still displayed as responses.

### View results

Results appear in the **HTTP Client** tool window. Each request is grouped with its response status, headers, and live bodies. JSON bodies are indented when valid; other text is shown unchanged. Credential-like headers are redacted, and response-derived values are withheld from dependent request details.

The tool window shows complete text bodies inline when they fit the display budget (256 KiB per response body, 256K characters per request body, and 1M characters of inline body text per run). For larger or binary bodies, use **Open Body Files Folder** or the displayed path to access the complete payload in a private temporary folder, up to 64 MiB of body files per run. Open or copy the file before starting another run or closing the project. The text console also caps cumulative output at 4M characters. Reaching a display or file size limit does not skip subsequent requests. Saved history still keeps only the original 4,096-character request preview and 4,096-byte response preview. Treat live output, temporary files, and history as sensitive.

### View request history

Each executed request is saved as a standalone pretty-printed JSON file under `.idea/http-client-ij/history/`. New records use `schemaVersion: 2` and include `recordedAt`, `request`, `response` or `error`, and assertion results; existing version 1 records remain unchanged. Run All writes one file per request, and the latest 100 files are retained.

Use the **History** tab in the **HTTP Client** tool window to search records, inspect saved requests and responses, replay a request after confirmation, or select two responses to compare their status, headers, and bodies side by side. Redacted headers are omitted during replay. Records with truncated bodies or unresolved variable references cannot be replayed. History files can contain response-body previews and other sensitive data; dependent requests retain response-reference templates rather than extracted values, so review history before sharing.

### Cancel a request

Choose **Tools | Cancel HTTP Request** to cancel the active request in the current project.

## Run from the command line

The CLI requires JDK 21. From the repository root, build the standalone distribution and check its options:

```bash
./gradlew :cli:installDist
cli/build/install/cli/bin/cli --help
```

Create an `.http` file and, if needed, `http-client.env.json` as shown in [Try it with JSONPlaceholder](#try-it-with-jsonplaceholder). Then run it from the project root:

```bash
cli/build/install/cli/bin/cli jsonplaceholder.http --env live --project-root .
```

`--env` selects values from `http-client.env.json` and `http-client.private.env.json`; omit it to use only file and dynamic variables. `--project-root` is optional; it defaults to the current directory if the request file is inside it, otherwise to the request file's directory. Timeout options can override the connect, read, and total-call limits independently:

```bash
cli/build/install/cli/bin/cli jsonplaceholder.http --env live --connect-timeout-seconds 5 --read-timeout-seconds 20 --call-timeout-seconds 45
```

Each timeout must be an integer from 1 to 3600 seconds. Defaults are 10 seconds to connect, 30 seconds to read, and 60 seconds total per request. For development without building the distribution, use:

```bash
./gradlew :cli:run --args='jsonplaceholder.http --env live --project-root .'
```

Add `--format json` to emit a JSON object containing `successful`, `exitCode`, and the readable result in `output`:

```bash
cli/build/install/cli/bin/cli jsonplaceholder.http --env live --format json
```

In the CLI, text bodies are shown inline within the same display budget. Larger or binary bodies are reported as not displayed; the CLI does not create temporary body files.

On Windows, use `cli\build\install\cli\bin\cli.bat` instead of the Unix script. Text is the default output format. Exit code `0` means requests completed without preparation, transport, assertion, or response-handler failures; `1` means one of those failures occurred; `2` means invalid CLI arguments or an unreadable/missing file. HTTP error statuses alone do not fail a run unless an assertion checks them. Sensitive-looking headers are redacted in output; credentials interpolated into URLs or bodies may still appear, so treat output as sensitive. On SIGINT or SIGTERM (Ctrl+C or process termination), the CLI cancels the active request, allows up to 10 seconds for the runner to finish, then exits.

## Try it with JSONPlaceholder

Create this project-root `http-client.env.json`:

```json
{
  "dev": {
    "host": "http://127.0.0.1:8080"
  },
  "live": {
    "host": "https://jsonplaceholder.typicode.com"
  }
}
```

Select **live** with **Tools | Select HTTP Environment** for JSONPlaceholder, or **dev** for a local API server on port 8080. The sample's `@baseUrl` resolves to the selected environment's `host`; `@postId` is a file variable. Then create `jsonplaceholder.http`, paste the complete sample below, and choose **Tools | Run All HTTP Requests in File**.

```http
@baseUrl = {{host}}
@postId = 1

### createPost
POST {{baseUrl}}/posts
Accept: application/json
Content-Type: application/json

{
    "title": "A sample post about - {{$random.uuid}}",
    "body": "Created from an IntelliJ HTTP file",
    "userId": 1
}

### getPost
# @assert status == 200
# @assert header Content-Type contains application/json
# @assert json $.id == 1
# @assert json $.title exists
GET {{baseUrl}}/posts/{{postId}}
Accept: application/json

### commentsForPost
GET {{baseUrl}}/comments?postId={{getPost.response.body.$.id}}
Accept: application/json
X-Post-Id: {{getPost.response.body.$.id}}

### listPostsByUser
GET {{baseUrl}}/posts?userId=1
Accept: application/json

### getAuthorFromCreatedPost
GET {{baseUrl}}/users/{{createPost.response.body.$.userId}}
Accept: application/json

### replacePost
PUT {{baseUrl}}/posts/{{postId}}
Accept: application/json
Content-Type: application/json

{
    "id": 1,
    "title": "Updated title",
    "body": "Updated body",
    "userId": 1
}

### updatePostTitle
PATCH {{baseUrl}}/posts/{{postId}}
Accept: application/json
Content-Type: application/json

{
    "title": "Patched title"
}

### deletePost
DELETE {{baseUrl}}/posts/{{postId}}
Accept: application/json

### countriesGraph
@countryCode = US

GRAPHQL https://countries.trevorblades.com/
X-GraphQL-Variables: {"code":"{{countryCode}}"}
X-GraphQL-Operation-Name: CountryByCode

query CountryByCode($code: ID!) {
  country(code: $code) {
    name
    capital
  }
}
```

`commentsForPost` uses the `id` from `getPost`'s JSON response; `getAuthorFromCreatedPost` uses the `userId` returned by `createPost`. These response references require running the whole file. The assertions on `getPost` demonstrate status, header, and JSON-body checks. The dynamic UUID in `createPost` is refreshed on each run. JSONPlaceholder simulates writes, so the POST, PUT, PATCH, and DELETE examples do not change its data.

### Try response assertions

Paste this into a separate `.http` file and run the whole file. The first request should pass; the second intentionally fails both checks. Run All still sends the second request and summarizes the failures:

```http
### passingChecks
# @assert status == 200
# @assert header Content-Type contains application/json
# @assert json $.id == 1
# @assert json $.title exists
GET https://jsonplaceholder.typicode.com/posts/1

### failingChecks
# @assert status == 201
# @assert json $.id == 999
GET https://jsonplaceholder.typicode.com/posts/1
```

The result ends with a summary like:

```text
ASSERTION SUMMARY
-----------------
4 passed, 2 failed
Request 2 — failingChecks — status == 201 — Expected status == 201, got 200.
Request 2 — failingChecks — json $.id == 999 — JSON selector '$.id' did not match the expected value.
```

### Try response handlers

A response-handler block starts with `> {%` and ends with `%}`. It is kept out of the request body and runs after the response arrives, before the next request in Run All. Unterminated and duplicate blocks prevent Run All from sending any requests. Handler logs, test results, and script errors appear under **RESPONSE HANDLER** in the output; they are not saved in request history. Failed tests and script errors do not prevent later Run All requests from running.

Handler code gets lightweight JavaScript highlighting for keywords, strings, comments, numbers, and constants, plus basic member completion for the supported `client`, `client.global`, `response`, `request`, and `console` APIs. This editor assistance does not require a JavaScript plugin.

Handlers can access `response.status`, `response.body`, `response.headers.valueOf(name)`, `response.headers.valuesOf(name)`, `response.contentType.mimeType` / `charset`, and the cookie arrays returned by `response.cookies()` and `response.cookiesByName(name)`. Cookie objects expose `name`, `value`, `domain`, `path`, `expiresAt`, `secure`, `httpOnly`, `persistent`, and `hostOnly`. JSON response bodies with a JSON Content-Type are exposed as JavaScript objects, arrays, and primitives; other bodies are exposed as text. The body capture limit is 1 MiB; if capture fails or exceeds the limit, the handler is skipped and the reason is shown. The read-only `request` object exposes the sent request's `method`, `url`, `headers.valueOf(name)`, `headers.valuesOf(name)`, and text `body`. Request and response headers or bodies may contain secrets or personal data; avoid logging sensitive values. `client.log` and `console.log` write logs. `client.assert` reports an error when called outside a test, `client.test(name, callback)` reports a named pass or failure after the script finishes, and `client.exit()` stops the current handler while still running tests registered before the exit.

The JavaScript context cannot access Java classes, files, processes, native code, or environment variables. Each handler is limited to 1,000,000 statements, 100 named tests, and 100 log messages of up to 4096 characters each. Script-created variables beyond the documented global store are not persisted.

#### Share values and headers between requests

Use `client.global.get`, `set`, `isEmpty`, `clear`, and `clearAll` to share values with later requests. `set` accepts strings, numbers, booleans, and `null`; serialize objects with `JSON.stringify` before storing them. Variable precedence is file variables, then global variables, then environment variables. Global headers can be set or cleared with `client.global.headers.set(name, value)` and `client.global.headers.clear(name)`. They apply only to later requests; an explicit header in a request overrides a global header of the same name. Values and headers remain in memory across independent request executions for the open project. **Run All** starts with empty global state, then shares values between requests in that run. State is not saved in request history and is discarded when the project closes. If a handler does not provide a referenced global variable, its dependent request is not sent. While global state is active, request details and history retain variable placeholders instead of resolved global values.

For example, capture a token from a login response and send it with the next request:

```http
### login
POST https://api.example.test/login
Content-Type: application/json

{"username":"demo","password":"secret"}

> {%
client.global.set("authToken", response.body.token);
client.global.headers.set("Authorization", `Bearer ${response.body.token}`);
%}

### profile
GET https://api.example.test/profile
```

#### Try it with JSONPlaceholder

Run the whole file. The first handler stores the response ID as a global variable and a global header; the next request uses both. Its handler checks that the global header was sent:

```http
### capturePostId
GET https://jsonplaceholder.typicode.com/posts/1
Accept: application/json

> {%
client.global.set("postId", response.body.id);
client.global.headers.set("X-Post-Id", response.body.id);
%}

### getCapturedPost
GET https://jsonplaceholder.typicode.com/posts/{{postId}}
Accept: application/json

> {%
client.test("global header was sent", () => {
  client.assert(request.headers.valueOf("X-Post-Id") === "1");
  client.assert(response.body.id === 1);
});
%}
```

Inspect response cookies and reuse one in a later request:

```http
### setSessionCookie
GET https://httpbin.org/cookies/set?session=sample-session

> {%
const session = response.cookiesByName("session")[0];
client.test("session cookie was set", () => client.assert(session?.value === "sample-session"));
if (session) client.global.set("sessionCookie", session.value);
%}

### readSessionCookie
GET https://httpbin.org/cookies
Cookie: session={{sessionCookie}}
```

Run a simple response check:

```http
### inspectPost
GET https://jsonplaceholder.typicode.com/posts/1
Accept: application/json

> {%
client.log("status", response.status);
client.test("post id is 1", () => client.assert(response.body.id === 1));
%}
```

A handler can follow a request body without becoming part of the body:

```http
### createPostWithHandler
POST https://jsonplaceholder.typicode.com/posts
Accept: application/json
Content-Type: application/json

{
  "title": "A sample post",
  "body": "Created from an IntelliJ HTTP file",
  "userId": 1
}

> {%
client.test("created post has an id", () => {
  client.assert(response.status === 201);
  client.assert(response.body.id === 101);
});
%}
```

### Try dynamic variables

Dynamic values can supply unique identifiers, timestamps, and random test data without file or environment declarations. Repeated uses of the same expression within one request share a value; each request execution generates fresh values.

```http
### createDynamicPost
POST https://jsonplaceholder.typicode.com/posts
X-Request-Id: {{$uuid}}
X-Request-Id-Again: {{$uuid}}
Content-Type: application/json

{
  "requestId": "{{$uuid}}",
  "createdAt": "{{$isoTimestamp}}",
  "createdEpoch": {{$timestamp}},
  "randomInt": {{$randomInt}},
  "boundedInteger": {{$random.integer(100, 500)}},
  "score": {{$random.float(10.5, 20.3)}},
  "name": "{{$random.alphabetic(8)}}",
  "code": "{{$random.alphanumeric(12)}}",
  "hex": "{{$random.hexadecimal(16)}}",
  "email": "{{$random.email}}"
}
```

Supported syntax is intentionally small:

- Requests use an absolute `http://` or `https://` URL and a valid HTTP method token.
- Requests may be separated by `###`; the text after the separator is shown as the request name.
- Optional `HTTP/1.1` on the request line forces HTTP/1.1. Without it, OkHttp negotiates the protocol.
- Headers use `Name: value`; repeated headers are preserved. HTTP methods, URLs, headers, comments, separators, and variables are syntax-colored. Basic completion suggests common header names and context-specific values. Typing `{{` opens variable completion with names from file declarations and the selected environment, plus supported `{{$...}}` dynamic variables. OpenAPI 3.x completion uses configured local JSON or YAML specifications to suggest methods, endpoint paths with path placeholders, operation query parameters, operation-specific headers and enum values, and schema-derived request-body examples. Request-body examples are available in an empty body for a matching operation.
- An empty line separates headers from an inline text body.
- **Code | Reformat Code** formats valid JSON (`application/json` or `+json`) and XML (`application/xml`, `text/xml`, or `+xml`) request bodies throughout the formatted range; Content-Type parameters are accepted. Invalid JSON/XML and unsupported content types are left unchanged. XML mixed content, namespaces, and CDATA are preserved. Indentation follows the HTTP file code style. The **Format HTTP Request Body** editor action formats only the body at the caret.
- Configure OpenAPI completion with a project-root `http-client.openapi.json` file containing spec paths relative to the project root, for example `{"specs":["api/openapi.yaml","api/admin.json"]}`. Only local OpenAPI 3.x specs are read; missing, malformed, or unsupported specs are ignored. Local component references are resolved for operation parameters and request-body schemas; external references are ignored. Use **Tools | Generate HTTP Request From OpenAPI** or the editor context menu to choose an operation and insert a starter request with sample parameter values and a schema-derived body example.
- `#` and `//` comment lines are accepted before a request or among its headers. Declarative response assertions use `# @assert` comments before the request line or among headers, before the blank line that starts a body. Supported checks are `status == 200` (also `!=`, `<`, `<=`, `>`, and `>=`), `header Content-Type contains application/json` (also `exists`, `==`, and `!=`), and `json $.items[0].id == 1` (also `!=` and `exists`). JSON equality values must be valid JSON literals; body selectors use the same simple selector syntax as response references. Header names are case-insensitive and values are compared case-sensitively. Assertion bodies are limited to 1 MiB. Malformed assertions block Run All before any request is sent. Assertion failures do not stop subsequent requests; each check is shown with its response and the final Run All summary lists failures. The command-line runner returns a non-zero exit code if any assertion fails.
- File variables use `@name = value` in a request-section preamble and `{{name}}` references in URLs, headers, bodies, and other variable values. Optional whitespace around the name is accepted, as in `{{ name }}`; spaces inside names are not supported. They are file-scoped across requests. Named requests can expose earlier responses to later requests in **Run All**: use a simple identifier in the separator (for example, `### login`), then reference JSON values with `{{login.response.body.$.data.token}}` or headers with `{{login.response.headers.X-Auth-Token}}`; response references also accept surrounding whitespace. Body selectors support `$`, `.property` (letters, digits, underscores, or hyphens), and numeric array indexes such as `$.items[0].id`. References must target a uniquely named earlier request; missing selectors stop the dependent request. Place response references directly in request URLs, headers, or bodies; response references are not evaluated in `@` variable declarations. Response bodies over 1 MiB cannot be used for body references. Response references are not available when running a single request under the caret. Dynamic values use `{{$uuid}}` or `{{$random.uuid}}`, `{{$timestamp}}` (Unix seconds), `{{$isoTimestamp}}` (UTC ISO-8601), and `{{$randomInt}}` (0–1000 inclusive). `{{$random.integer(from, to)}}` and `{{$random.float(from, to)}}` use an inclusive lower and exclusive upper bound; each also supports no arguments, defaulting to 0–1000. `{{$random.alphabetic(length)}}`, `{{$random.alphanumeric(length)}}`, and `{{$random.hexadecimal(length)}}` require a length from 1 to 65,536; alphanumeric values may contain underscores. `{{$random.email}}` generates an address at `example.com`. Identical dynamic expressions reuse their generated value within one request; values are refreshed for each request execution. Invalid dynamic variable names or arguments block Run All before any request is sent.
- Public `http-client.env.json` and private `http-client.private.env.json` files provide scalar values. The selected environment is remembered per request file; use **Tools | Select HTTP Environment** to switch it. The different-environment gutter option does not change the remembered environment. Only the environment name is stored, not its values. Private values override public values, and file variables override environment values. The closest matching file of each kind from the request directory up to the project root is used.

### GraphQL over HTTP

The `countriesGraph` request above uses a raw GraphQL document with variables and an operation name. It is sent as an HTTP POST with a JSON body and `Content-Type: application/json`; `Accept` defaults to `application/graphql-response+json, application/json`. The `X-GraphQL-Variables` and `X-GraphQL-Operation-Name` metadata headers become standard GraphQL request fields and are not sent to the server. For interactive testing, open the endpoint in [Apollo Sandbox](https://studio.apollographql.com/sandbox/explorer?endpoint=https%3A%2F%2Fcountries.trevorblades.com%2F) and use operation variables `{"code":"US"}`.

Alternatively, use a standard JSON GraphQL request envelope as the body, with `query` and optional `variables` and `operationName` fields. Both forms use the existing file, environment, dynamic, and response variable resolution. Completion includes the `GRAPHQL` request method and `query`/`mutation` operation keywords; schema-aware completion, schema introspection tooling, and subscriptions are out of scope.

Unresolved, cyclic, malformed, and unsupported variable references block execution. All requests and variable substitutions are validated before Run All sends anything; response selectors are checked after their source response arrives and before the dependent request is sent. Header substitutions containing line breaks are rejected. Response-derived values are not included in the dependent request's displayed or saved request details; response previews in history may still contain sensitive data, so review history before sharing. Full JSONPath, script-created variables, relative URLs, external body files, WebSocket, and gRPC requests are not implemented. The response script API is limited to the `response`, `request`, `client.log`/`console.log`, `client.assert`, `client.test`, and `client.exit` members documented in Try response handlers. Redirects are not followed. Requests have 10-second connect, 30-second read, and 60-second total timeouts. The response preview is limited to 4096 bytes. Network failures show the exception type without its message to avoid exposing request URLs or secrets in diagnostics.

Parser, variable-resolution, environment-loading, and transport tests include response chaining, sequential Run All ordering, cancellation preventing later requests, preflight validation, local HTTP requests, and requests routed through an ephemeral test proxy. Requests use IntelliJ's configured proxy selector and IDE-managed credentials for HTTP Basic proxy challenges. Other proxy-authentication schemes, custom IDE trust-store behavior, and binary response handling are not implemented.

The plugin does not use JetBrains' proprietary HTTP Client APIs or implementation code. It currently claims the `.http` and `.rest` extensions; if another plugin owns either extension, users may need to change the file association in IDE settings.

## License

Licensed under the [MIT License](LICENSE).
