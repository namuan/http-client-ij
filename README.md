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

Open a `.http` or `.rest` file, place the caret anywhere within a request, and choose **Tools | Run HTTP Request Under Caret**. You can also click a request's gutter icon and choose **Run Request** (using the saved environment or selecting one to remember) or **Run Request in a different environment** (choose an environment for this request only; the saved choice is unchanged). To execute the whole file, choose **Tools | Run All HTTP Requests in File**. Run All validates the complete file before sending anything, then runs requests sequentially and stops on cancellation or a transport/preparation error. HTTP error statuses are still displayed as responses. Results appear in the **HTTP Client** tool window. Each execution groups the resolved request line, headers, and inline body with the response status, headers, and body preview. Credential-like request and response headers are redacted; resolved URLs and bodies are shown, with request body output limited to 4096 characters. Each executed request/response is also saved as a standalone pretty-printed JSON file with `schemaVersion`, `recordedAt`, `request`, and `response` or `error` fields under `.idea/http-client-ij/history/`; Run All writes one file per request, and the latest 100 files are retained. These local history files include resolved URLs and body previews, so review them before sharing. Choose **Tools | Cancel HTTP Request** to cancel the active request in that project.

Supported syntax is intentionally small:

- Requests use an absolute `http://` or `https://` URL and a valid HTTP method token.
- Requests may be separated by `###`; the text after the separator is shown as the request name.
- Optional `HTTP/1.1` on the request line forces HTTP/1.1. Without it, OkHttp negotiates the protocol.
- Headers use `Name: value`; repeated headers are preserved. HTTP methods, URLs, headers, comments, separators, and variables are syntax-colored. Basic completion suggests common header names, context-specific values, and `{{variable}}` names from file declarations and the selected environment. OpenAPI 3.x method and endpoint completion is enabled for configured local JSON or YAML specifications.
- An empty line separates headers from an inline text body.
- **Code | Reformat Code** formats valid JSON (`application/json` or `+json`) and XML (`application/xml`, `text/xml`, or `+xml`) request bodies throughout the formatted range; Content-Type parameters are accepted. Invalid JSON/XML and unsupported content types are left unchanged. XML mixed content, namespaces, and CDATA are preserved. Indentation follows the HTTP file code style. The **Format HTTP Request Body** editor action formats only the body at the caret.
- Configure OpenAPI completion with a project-root `http-client.openapi.json` file containing spec paths relative to the project root, for example `{"specs":["api/openapi.yaml","api/admin.json"]}`. Only local OpenAPI 3.x specs are read; missing, malformed, or unsupported specs are ignored. Completion offers methods on request lines and matching full endpoint URLs, including `{parameter}` placeholders from templated paths.
- `#` and `//` comment lines are accepted before a request or among its headers.
- File variables use `@name = value` in a request-section preamble and `{{name}}` references in URLs, headers, bodies, and other variable values. They are file-scoped across requests.
- Public `http-client.env.json` and private `http-client.private.env.json` files provide scalar values. The selected environment is remembered per request file; use **Tools | Select HTTP Environment** to switch it. The different-environment gutter option does not change the remembered environment. Only the environment name is stored, not its values. Private values override public values, and file variables override environment values. The closest matching file of each kind from the request directory up to the project root is used.

Unresolved, cyclic, malformed, and unsupported variable references block execution. All requests and variable substitutions are validated before Run All sends anything. Header substitutions containing line breaks are rejected. Dynamic/system variables, JSONPath, per-request/script variables, relative URLs, external body files, scripting, and WebSocket/GraphQL/gRPC requests are not implemented. Redirects are not followed. Requests have 10-second connect, 30-second read, and 60-second total timeouts. The response preview is limited to 4096 bytes. Network failures show the exception type without its message to avoid exposing request URLs or secrets in diagnostics.

Parser, variable-resolution, environment-loading, and transport tests include sequential Run All ordering, cancellation preventing later requests, preflight validation, local HTTP requests, and requests routed through an ephemeral test proxy. Requests use IntelliJ's configured proxy selector and IDE-managed credentials for HTTP Basic proxy challenges. Other proxy-authentication schemes, custom IDE trust-store behavior, and binary response handling are not implemented.

The plugin does not use JetBrains' proprietary HTTP Client APIs or implementation code. It currently claims the `.http` and `.rest` extensions; if another plugin owns either extension, users may need to change the file association in IDE settings.

## License

Licensed under the [MIT License](LICENSE).
