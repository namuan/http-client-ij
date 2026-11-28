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

Run `./gradlew test buildPlugin verifyPlugin` to run tests, create the plugin ZIP, and check compatibility with the target IDE. The ZIP is written to `build/distributions`. Run `./gradlew runIde` to launch a sandbox IDE with the plugin enabled.

## Run a request

Open a `.http` or `.rest` file, place the caret anywhere within a request, and choose **Tools | Run HTTP Request Under Caret**. You can also click a request's gutter icon and choose **Run Request** (using the saved environment or selecting one to remember) or **Run Request in a different environment** (choose an environment for this request only; the saved choice is unchanged). To execute the whole file, choose **Tools | Run All HTTP Requests in File**. Run All validates the complete file before sending anything, then runs requests sequentially and stops on cancellation or a transport/preparation error. Assertion failures are reported but do not prevent later requests from running. HTTP error statuses are still displayed as responses. Results appear in the **HTTP Client** tool window. Each execution groups request details with the response status, headers, and body preview. Credential-like request and response headers are redacted; request body output is limited to 4096 characters, and response-derived values are withheld from dependent request details. Each executed request/response is also saved as a standalone pretty-printed JSON file under `.idea/http-client-ij/history/`; new records use `schemaVersion: 2` and include `recordedAt`, `request`, `response` or `error`, and assertion results, while existing version 1 records remain unchanged; Run All writes one file per request, and the latest 100 files are retained. History files can contain response-body previews and other sensitive data; dependent requests retain response-reference templates rather than extracted values, so review history before sharing. Choose **Tools | Cancel HTTP Request** to cancel the active request in that project.

## Try it with JSONPlaceholder

Create a file such as `jsonplaceholder.http`, paste this sample, and use **Tools | Run All HTTP Requests in File**. It exercises GET, query parameters, headers, JSON request bodies, file variables, and response chaining:

```http
@baseUrl = https://jsonplaceholder.typicode.com
@postId = 1

### getPost
# @assert status == 200
# @assert header Content-Type contains application/json
# @assert json $.id == 1
GET {{baseUrl}}/posts/{{postId}}
Accept: application/json

### commentsForPost
# @assert status == 200
# @assert json $[0].postId == 1
GET {{baseUrl}}/comments?postId={{getPost.response.body.$.id}}
Accept: application/json
X-Post-Id: {{getPost.response.body.$.id}}

### listPostsByUser
GET {{baseUrl}}/posts?userId=1
Accept: application/json

### createPost
# @assert status == 201
# @assert json $.userId == 1
POST {{baseUrl}}/posts
Accept: application/json
Content-Type: application/json

{"title":"A sample post","body":"Created from an IntelliJ HTTP file","userId":1}

### getAuthorFromCreatedPost
# @assert status == 200
# @assert json $.id == 1
GET {{baseUrl}}/users/{{createPost.response.body.$.userId}}
Accept: application/json

### replacePost
PUT {{baseUrl}}/posts/{{postId}}
Accept: application/json
Content-Type: application/json

{"id":1,"title":"Updated title","body":"Updated body","userId":1}

### updatePostTitle
PATCH {{baseUrl}}/posts/{{postId}}
Accept: application/json
Content-Type: application/json

{"title":"Patched title"}

### deletePost
DELETE {{baseUrl}}/posts/{{postId}}
Accept: application/json
```

`commentsForPost` uses the `id` from `getPost`'s JSON response. `getAuthorFromCreatedPost` uses the `userId` returned by `createPost`. These references work when running the whole file; running an individual request that contains a response reference is intentionally unsupported. The `# @assert` comments demonstrate status, header, and JSON-body checks; Run All shows a pass/fail summary after execution. JSONPlaceholder simulates writes rather than persisting them, so the POST, PUT, PATCH, and DELETE examples won't change its data. The compact JSON bodies are also handy for trying **Code | Reformat Code** or **Format HTTP Request Body**. Request and response details, timing, and history files are available after execution in the **HTTP Client** tool window and `.idea/http-client-ij/history/`.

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

### Try environment selection

To supply the base URL and post ID from an environment instead of the file variables above, remove the two `@` declarations from `jsonplaceholder.http` and create a project-root `http-client.env.json`:

```json
{
  "post-one": {
    "baseUrl": "https://jsonplaceholder.typicode.com",
    "postId": "1"
  },
  "post-two": {
    "baseUrl": "https://jsonplaceholder.typicode.com",
    "postId": "2"
  }
}
```

Choose **Tools | Select HTTP Environment**, select `post-one` or `post-two`, then run the file. Switch environments to see the requests using different posts. File variables take precedence over environment values, so the `@baseUrl` and `@postId` declarations must be removed for this example.

Supported syntax is intentionally small:

- Requests use an absolute `http://` or `https://` URL and a valid HTTP method token.
- Requests may be separated by `###`; the text after the separator is shown as the request name.
- Optional `HTTP/1.1` on the request line forces HTTP/1.1. Without it, OkHttp negotiates the protocol.
- Headers use `Name: value`; repeated headers are preserved. HTTP methods, URLs, headers, comments, separators, and variables are syntax-colored. Basic completion suggests common header names and context-specific values. Typing `{{` opens variable completion with names from file declarations and the selected environment, plus supported `{{$...}}` dynamic variables. OpenAPI 3.x method and endpoint completion is enabled for configured local JSON or YAML specifications.
- An empty line separates headers from an inline text body.
- **Code | Reformat Code** formats valid JSON (`application/json` or `+json`) and XML (`application/xml`, `text/xml`, or `+xml`) request bodies throughout the formatted range; Content-Type parameters are accepted. Invalid JSON/XML and unsupported content types are left unchanged. XML mixed content, namespaces, and CDATA are preserved. Indentation follows the HTTP file code style. The **Format HTTP Request Body** editor action formats only the body at the caret.
- Configure OpenAPI completion with a project-root `http-client.openapi.json` file containing spec paths relative to the project root, for example `{"specs":["api/openapi.yaml","api/admin.json"]}`. Only local OpenAPI 3.x specs are read; missing, malformed, or unsupported specs are ignored. Completion offers methods on request lines and matching full endpoint URLs, including `{parameter}` placeholders from templated paths.
- `#` and `//` comment lines are accepted before a request or among its headers. Declarative response assertions use `# @assert` comments before the request line or among headers, before the blank line that starts a body. Supported checks are `status == 200` (also `!=`, `<`, `<=`, `>`, and `>=`), `header Content-Type contains application/json` (also `exists`, `==`, and `!=`), and `json $.items[0].id == 1` (also `!=` and `exists`). JSON equality values must be valid JSON literals; body selectors use the same simple selector syntax as response references. Header names are case-insensitive and values are compared case-sensitively. Assertion bodies are limited to 1 MiB. Malformed assertions block Run All before any request is sent. Assertion failures do not stop subsequent requests; each check is shown with its response and the final Run All summary lists failures. A future CLI should exit non-zero when any assertion fails; this plugin does not currently provide a CLI.
- File variables use `@name = value` in a request-section preamble and `{{name}}` references in URLs, headers, bodies, and other variable values. They are file-scoped across requests. Named requests can expose earlier responses to later requests in **Run All**: use a simple identifier in the separator (for example, `### login`), then reference JSON values with `{{login.response.body.$.data.token}}` or headers with `{{login.response.headers.X-Auth-Token}}`. Body selectors support `$`, `.property` (letters, digits, underscores, or hyphens), and numeric array indexes such as `$.items[0].id`. References must target a uniquely named earlier request; missing selectors stop the dependent request. Place response references directly in request URLs, headers, or bodies; response references are not evaluated in `@` variable declarations. Response bodies over 1 MiB cannot be used for body references. Response references are not available when running a single request under the caret. Dynamic values use `{{$uuid}}` or `{{$random.uuid}}`, `{{$timestamp}}` (Unix seconds), `{{$isoTimestamp}}` (UTC ISO-8601), and `{{$randomInt}}` (0–1000 inclusive). `{{$random.integer(from, to)}}` and `{{$random.float(from, to)}}` use an inclusive lower and exclusive upper bound; each also supports no arguments, defaulting to 0–1000. `{{$random.alphabetic(length)}}`, `{{$random.alphanumeric(length)}}`, and `{{$random.hexadecimal(length)}}` require a length from 1 to 65,536; alphanumeric values may contain underscores. `{{$random.email}}` generates an address at `example.com`. Identical dynamic expressions reuse their generated value within one request; values are refreshed for each request execution. Invalid dynamic variable names or arguments block Run All before any request is sent.
- Public `http-client.env.json` and private `http-client.private.env.json` files provide scalar values. The selected environment is remembered per request file; use **Tools | Select HTTP Environment** to switch it. The different-environment gutter option does not change the remembered environment. Only the environment name is stored, not its values. Private values override public values, and file variables override environment values. The closest matching file of each kind from the request directory up to the project root is used.

Unresolved, cyclic, malformed, and unsupported variable references block execution. All requests and variable substitutions are validated before Run All sends anything; response selectors are checked after their source response arrives and before the dependent request is sent. Header substitutions containing line breaks are rejected. Response-derived values are not included in the dependent request's displayed or saved request details; response previews in history may still contain sensitive data, so review history before sharing. Full JSONPath, script-created variables, relative URLs, external body files, scripting, and WebSocket/GraphQL/gRPC requests are not implemented. Redirects are not followed. Requests have 10-second connect, 30-second read, and 60-second total timeouts. The response preview is limited to 4096 bytes. Network failures show the exception type without its message to avoid exposing request URLs or secrets in diagnostics.

Parser, variable-resolution, environment-loading, and transport tests include response chaining, sequential Run All ordering, cancellation preventing later requests, preflight validation, local HTTP requests, and requests routed through an ephemeral test proxy. Requests use IntelliJ's configured proxy selector and IDE-managed credentials for HTTP Basic proxy challenges. Other proxy-authentication schemes, custom IDE trust-store behavior, and binary response handling are not implemented.

The plugin does not use JetBrains' proprietary HTTP Client APIs or implementation code. It currently claims the `.http` and `.rest` extensions; if another plugin owns either extension, users may need to change the file association in IDE settings.

## License

Licensed under the [MIT License](LICENSE).
