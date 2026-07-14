# Gerrit AI Review Agent for ChatGPT

`ai-review-agent-chatgpt` is one self-contained plugin JAR for Gerrit 3.14.1. It
connects Gerrit's native Review Agent panel to OpenAI without requiring the
`ai-review-agent-provider`, Groovy provider, `secure-config`, or a separately
installed Groovy script.

The backend is Java 21. A small dependency-free JavaScript resource is bundled
inside the JAR because Gerrit's native Review Agent provider API is a browser
API.

## Features

- Registers directly with Gerrit's native `aiCodeReview()` API.
- Adds **Help me review**, **Summarize change**, and free-form chat actions.
- Discovers the current user's OpenAI models and exposes only a built-in exact
  allow-list of Responses-compatible text models; administrators can narrow it
  further.
- Supports backward-compatible per-user keys or an opt-in, administrator-funded
  site credential through Gerrit's `SecureStore` abstraction.
- Uses OpenAI's Responses API with `store: false`.
- Enforces Gerrit's `aiReview` permission again on the server.
- Rejects review requests whose Gerrit change is private.
- Builds deterministic, bounded diff context on the server from the authorized
  current patch set, and skips binary files and `/COMMIT_MSG`.
- Bounds complete review pipelines per Gerrit JVM/plugin instance and to one
  active pipeline per Gerrit account on that instance, including model
  discovery and diff construction.
- Never posts AI output as a Gerrit review comment automatically. The user stays
  in control inside the Review Agent panel.

## Requirements

- Gerrit Code Review 3.14.1
- JDK 21 or newer for compilation; bytecode is emitted for Java 21
- Maven 3.9.x
- Node.js 18 or newer (the dependency-free frontend test runs from Maven)
- An OpenAI API key for each enabled user, or a dedicated OpenAI Project
  service-account key when site mode is enabled

## Build

```bash
mvn clean verify
```

The single deployable artifact is:

```text
target/ai-review-agent-chatgpt.jar
```

The frontend harness has no npm dependencies and is run automatically by
`mvn verify`; it can also be run directly:

```bash
node src/test/js/review-agent.test.cjs
```

## Install

Copy the JAR to the Gerrit site and reload it:

```bash
cp target/ai-review-agent-chatgpt.jar "$GERRIT_SITE/plugins/"
ssh -p 29418 admin@your-gerrit-host \
  gerrit plugin reload ai-review-agent-chatgpt
```

The JAR manifest pins `Gerrit-ApiVersion: 3.14.1`; rebuild and retest it before
deploying to a different Gerrit major/minor release.

## Apply configuration changes

After editing this plugin's values in `gerrit.config`, first refresh Gerrit's
server-configuration snapshot and then reload the plugin:

```bash
ssh -p 29418 admin@your-gerrit-host gerrit reload-config
ssh -p 29418 admin@your-gerrit-host \
  gerrit plugin reload ai-review-agent-chatgpt
```

On Gerrit 3.14.1, plugin reload alone does not reread `gerrit.config`. The first
command updates Gerrit's cached snapshot; the second recreates this plugin's
immutable settings from it.

## Configure access

Gerrit 3.14.1 temporarily treats `aiReview` as default-allow when no rule is
configured. For an explicit allow-list, add a rule such as this to
`All-Projects`:

```ini
[access "refs/heads/*"]
  aiReview = group AI Reviewers
```

Gerrit administrators do not bypass this permission.

Site-funded mode adds a separate global capability with administrator fallback
disabled. Grant it explicitly in the `All-Projects` project configuration:

```ini
[capability]
  ai-review-agent-chatgpt-useSiteOpenAiCredential = group AI Reviewers
```

The capability controls who may spend the shared credential. Site mode also
requires an exact project allow-list, described below.

## Configure allowed models

The plugin's built-in exact allow-list is:

- `gpt-5.6`
- `gpt-5.6-sol`
- `gpt-5.6-terra`
- `gpt-5.6-luna`
- `gpt-4.1`
- `gpt-4.1-mini`
- `gpt-4.1-nano`
- `gpt-4.1-2025-04-14`
- `gpt-4.1-mini-2025-04-14`
- `gpt-4.1-nano-2025-04-14`

This list deliberately contains exact Responses-compatible model IDs rather
than accepting arbitrary `gpt-*` IDs. To restrict a site to a subset, repeat
`allowedModel` in `gerrit.config`, then apply the two-command
configuration-reload sequence above:

```ini
[plugin "ai-review-agent-chatgpt"]
  allowedModel = gpt-5.6
  allowedModel = gpt-4.1
```

Every configured value must be in the built-in list; blank, misspelled, or
unknown values cause plugin initialization to fail. Site configuration cannot
expand the built-in list. The selected model must also be present in the
effective credential's OpenAI model list.

## Configure a user API key

1. Open the Gerrit user settings/profile page.
2. Find **ChatGPT API key**.
3. Paste an OpenAI API key and select **Set key**.
4. Open a non-private change and start **Review Agent**.

The profile endpoint exposes status, mode, source, manageability, and
authorization booleans. It never returns the key. Deleting the key removes only
the account-scoped entry.

Serve the Gerrit UI over HTTPS so keys are protected between the user's browser
and Gerrit. The plugin's outbound endpoint is fixed to OpenAI's HTTPS API and
redirect following is disabled.

`SecureStore` protection depends on the Gerrit site's configured implementation.
Gerrit's default file-backed store relies on `secure.config` filesystem
permissions; it does not promise encryption at rest. Use an encrypting external
`SecureStore` implementation if that is an operational requirement.

Keys remain stored until a user explicitly deletes them. Account deactivation
and plugin removal do not automatically remove SecureStore entries; include key
deletion in account offboarding and plugin-uninstall procedures.

## Configure one site API key

Per-user mode remains the default. To fund reviews centrally, create a dedicated
OpenAI Project service account (not a human user's key), then add the following
to `$GERRIT_SITE/etc/gerrit.config`:

```ini
[plugin "ai-review-agent-chatgpt"]
  credentialMode = site
  siteAllowedProject = example/project
  siteMaxRequestsPerHour = 100
  siteMaxRequestsPerUserPerHour = 10
  siteMaxTokensPerHour = 42000000
  siteMaxTokensPerUserPerHour = 4200000
```

`siteAllowedProject` is an exact, repeatable allow-list. It is deliberately
deny-all when empty, independently of Gerrit's `aiReview` permission.

Store the OpenAI key and a separate, stable 256-bit HMAC key in
`$GERRIT_SITE/etc/secure.config`:

```ini
[plugin "ai-review-agent-chatgpt"]
  apiKey = sk-...
  safetyIdentifierKey = BASE64URL_32_BYTE_SECRET
```

One way to generate the second value is:

```bash
openssl rand -base64 32 | tr '+/' '-_' | tr -d '='
```

Keep `safetyIdentifierKey` stable across OpenAI key rotations and shared by
all Gerrit primaries. It is used only to produce pseudonymous OpenAI
`safety_identifier` values and must be different from the OpenAI API key.
After changing modes or policy, apply the server-config/plugin reload sequence
above. Changing only `safetyIdentifierKey` requires a plugin reload. OpenAI
API-key rotation is detected on the next request without a reload. In site mode
existing personal keys remain stored for rollback but are ignored, and
profile-page PUT/DELETE operations are disabled.

If a retained personal key must be erased while site mode remains active, use
the configured SecureStore implementation's administrator procedure to remove
that account-scoped plugin entry. The plugin intentionally exposes no
credential-mutation REST path in site mode.

## Data sent to OpenAI

For each chat turn the plugin can send:

- the user's question (bounded to 16,000 characters);
- change number, project, branch, subject, and current revision;
- a server-generated, bounded textual representation of the authorized current
  patch-set diffs and explicit coverage/omission counts.

It does not send chat history, an API key in the request body, or binary file
contents. The backend rejects a private change before reading its context or API
key. Repository content is labeled as untrusted data in both the generated prompt
and the OpenAI `instructions` field.

The free-form user question is intentionally forwarded to OpenAI and cannot be
provenance-checked. Users must not paste private or otherwise restricted content
into a question on an allowed change.

Changes with more than 10,000 changed files are rejected before their paths are
copied or sorted. Within that ceiling, server-side bounds are 40 candidate
paths, 20 text files, 12,000 characters per file, 60,000 diff characters total,
2,000 characters per repository line, and 100,000 characters for the generated
prompt. The OpenAI request additionally caps generated output at 4,096 tokens
and response bytes/text are bounded. Files above 2 MiB, size deltas above 2 MiB,
or files with more than 20,000 changed lines are skipped before Gerrit
materializes their diff, with an explicit coverage count.

One monotonic 105-second backend deadline covers model validation, context
construction, final patch-set revalidation, and the Responses API call. The
browser uses a 180-second deadline and will not start the review POST unless at
least 115 seconds remain, preventing a late OpenAI call after the UI has already
timed out.

Per Gerrit JVM/plugin instance, at most eight complete review/model-discovery
operations run concurrently and at most one runs per account. Site mode further
limits shared outbound calls to four, applies rolling per-user/site request and
token quotas, reserves a conservative maximum token allowance before each
review, and reconciles it with Responses API usage. Successful shared model
discovery is cached once per site credential. Provider 429/5xx failures open a
bounded shared circuit; 401/403 credential failures remain latched until key
rotation or plugin reload. Site-funded calls are not retried internally, so one
admitted request creates one provider attempt. Per-user calls retain up to two
bounded retries for transient 429/502/503/504 responses.

All quota, cache, concurrency, and circuit state is instance-local and resets on
plugin reload. A multi-primary deployment must divide configured ceilings
across nodes and use OpenAI Project rate/spend limits as the authoritative
provider-side guardrail.

GPT-5.6 requests explicitly use low reasoning effort so the 4,096-token budget
is primarily available for a timely review. Incomplete Responses and refusals
are surfaced as fixed errors rather than presenting partial or provider-supplied
text as a completed review.

Requests use `store: false`. This disables storage for later API retrieval, but
does not by itself promise zero provider-side safety or abuse-monitoring
retention; evaluate the current OpenAI data controls for your deployment.

## REST API

All endpoints require authentication and are namespaced by the plugin:

- `GET|PUT|DELETE /accounts/self/ai-review-agent-chatgpt~credentials`
- `GET /accounts/self/ai-review-agent-chatgpt~models`
- `GET /changes/{change-id}/ai-review-agent-chatgpt~models`
- `POST /changes/{change-id}/ai-review-agent-chatgpt~review`

See `Documentation/rest-api.md` in the built JAR for request and response
schemas.

## Development notes

This is a clean-room Java implementation based on Gerrit 3.14.1's Apache-2.0
plugin APIs and OpenAI's public HTTP API. It does not copy the BSL-licensed
implementation of GerritForge's provider or current Groovy provider.

## License

Apache License 2.0. See [LICENSE](LICENSE).
