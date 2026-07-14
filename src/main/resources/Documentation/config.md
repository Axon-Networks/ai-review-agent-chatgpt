Configuration
=============

No server-side credential configuration is required in the default `per_user`
mode. Sites may instead opt into one administrator-funded credential with
`credentialMode = site`. Sites can also restrict model IDs as described below.

Credential storage
------------------

API keys are stored by account ID through Gerrit's `SecureStore` abstraction in
a plugin-scoped subsection. They are write-only from the REST/UI surface.

The default Gerrit `SecureStore` is file-backed and protects `secure.config`
with filesystem permissions; it does not guarantee encryption. Sites that need
encryption at rest should configure an appropriate `SecureStore`
implementation.

Serve Gerrit over HTTPS whenever users configure credentials. API keys remain in
SecureStore until explicitly deleted; account deactivation and plugin removal do
not clean them up automatically. Delete keys during account offboarding and
before uninstalling the plugin.

The credential endpoint accepts at most 1,024 printable non-whitespace ASCII
characters, rejects control characters, and never returns the stored value.

Credential modes
----------------

The default is backward-compatible per-user credentials:

```
[plugin "ai-review-agent-chatgpt"]
  credentialMode = per_user
```

The only other accepted value is `site`; unknown or blank values prevent plugin
initialization. Site mode never falls back to a personal key, including after a
provider failure. Existing personal keys remain stored but ignored so changing
back to `per_user` is non-destructive.

For site mode, create a dedicated OpenAI Project service account rather than
using a human's key. Add to `gerrit.config`:

```
[plugin "ai-review-agent-chatgpt"]
  credentialMode = site
  siteAllowedProject = example/project
```

`siteAllowedProject` is repeatable and exact. An empty list denies every
project. This fail-closed data-scope control is additional to Gerrit's
`aiReview` permission.

Add the two secrets to `secure.config`:

```
[plugin "ai-review-agent-chatgpt"]
  apiKey = sk-...
  safetyIdentifierKey = BASE64URL_32_BYTE_SECRET
```

Generate the independent HMAC key, for example, with:

```
openssl rand -base64 32 | tr '+/' '-_' | tr -d '='
```

The safety key must decode to exactly 32 bytes, be identical on all Gerrit
primaries, remain stable across OpenAI-key rotation, and never equal or derive
from the OpenAI key. Site mode fails closed during plugin initialization when
this key is missing or malformed. The plugin uses it to HMAC Gerrit account IDs
into Base64URL OpenAI `safety_identifier` values of 43 characters; raw account
IDs are not sent in that field.

Reload the plugin after changing `safetyIdentifierKey`; the singleton HMAC
generator reads it during initialization. The OpenAI `apiKey` is resolved for
each operation, so rotating that key does not require a plugin reload.

The site key is read-only from plugin REST endpoints. In site mode the profile
page identifies the credential as administrator-managed and hides personal-key
controls; direct personal-key PUT and DELETE calls return `409 Conflict`.
Operators who must erase a retained personal key while site mode remains active
must use their SecureStore implementation's administrative procedure; the
plugin does not expose any credential-mutation REST path in site mode.

Applying configuration changes
------------------------------

After changing this plugin's values in `gerrit.config`, refresh Gerrit's cached
server configuration before reloading the plugin:

```
ssh -p 29418 admin@your-gerrit-host gerrit reload-config
ssh -p 29418 admin@your-gerrit-host \
  gerrit plugin reload ai-review-agent-chatgpt
```

On Gerrit 3.14.1, plugin reload alone does not reread `gerrit.config`.
`gerrit reload-config` refreshes the server snapshot; plugin reload then
recreates the immutable credential mode, project allow-list, quotas, and model
policy. Changing only `safetyIdentifierKey` needs plugin reload but not
`reload-config`. The site OpenAI `apiKey` is checked through SecureStore's
outdated/reload contract on every site-key resolution and requires neither
command.

Allowed models
--------------

The plugin dynamically intersects the account's discovered OpenAI models with
this built-in exact allow-list:

* `gpt-5.6`
* `gpt-5.6-sol`
* `gpt-5.6-terra`
* `gpt-5.6-luna`
* `gpt-4.1`
* `gpt-4.1-mini`
* `gpt-4.1-nano`
* `gpt-4.1-2025-04-14`
* `gpt-4.1-mini-2025-04-14`
* `gpt-4.1-nano-2025-04-14`

The exact list prevents an unrelated or newly introduced `gpt-*` model from
becoming available automatically. A site can further restrict the built-in list
with repeated values in `gerrit.config`:

```
[plugin "ai-review-agent-chatgpt"]
  allowedModel = gpt-5.6
  allowedModel = gpt-4.1
```

Apply the server-config/plugin reload sequence above after changing the list.
Every configured value must be in the built-in list; blank, misspelled, or
unknown values are rejected during plugin initialization. Site configuration
cannot add a model that the plugin does not already support. A requested model
must be both listed by the effective OpenAI credential and allowed by site
policy. Successful model discovery is cached for five minutes without caching
the API key itself. The cache is capped at 512 credential identities; per-user
identities remain isolated, while site mode has one shared identity. Entries
store only scope, an internal rotation fingerprint, expiry, and filtered model
IDs; fingerprints are never logged.

AI Review permission
--------------------

Every review request checks the Gerrit `aiReview` permission on the change.
Gerrit 3.14.1 temporarily uses default-allow behavior when no `aiReview` rule is
present. An explicit allow-list can be configured in `All-Projects`:

```
[access "refs/heads/*"]
  aiReview = group AI Reviewers
```

Site mode additionally requires the plugin-owned global capability. Grant it in
the `All-Projects` project configuration:

```
[capability]
  ai-review-agent-chatgpt-useSiteOpenAiCredential = group AI Reviewers
```

The permission is constructed with Gerrit administrator fallback disabled, so
administrators also need an explicit grant. Account-scoped model discovery
checks this capability before reading the site key. Gerrit's native Review
Agent uses the change-scoped model endpoint, which additionally checks
`aiReview`, the exact project allow-list, and the private-change rule before
showing models or actions. Review requests recheck those controls immediately
before the provider call and before returning a result.

Private changes
---------------

Review requests for private changes are rejected before the API key is loaded
or an outbound OpenAI request is started. The Java backend, not the browser,
loads repository metadata and diffs from the exact authorized patch set.

The user question is free-form text intentionally sent to OpenAI. Users must not
paste private content into a question for a different, allowed change; arbitrary
text cannot be provenance-checked.

Data limits
-----------

The Java backend applies these context limits:

* changes above 10,000 changed files are rejected before path copying or sorting
* 40 candidate paths inspected
* 20 text files included
* 12,000 characters per file
* 60,000 diff characters total
* 2,000 characters per line
* files above 2 MiB, size deltas above 2 MiB, or more than 20,000 changed lines
  are skipped before diff materialization
* 16,000 characters of user question
* 100,000 characters in the final generated prompt

Coverage counts in the generated prompt identify candidate-limit, file-limit,
binary, failed, and truncated omissions. OpenAI output is capped at 4,096 tokens;
response bytes and extracted assistant text are also bounded.

Per Gerrit JVM/plugin instance, at most eight complete model-discovery/review
pipelines can be active, and at most one can be active per Gerrit account on
that instance. Review admission is held across model validation, Gerrit diff
construction, final revision revalidation, and the outbound call. Excess calls
fail immediately with HTTP 429 before diffs are built. Upstream failures apply
an account-local exponential cooldown from 1 to 30 seconds; cooldown records
expire after ten minutes and are capped at 10,000 accounts. A multi-primary
deployment has separate limits and caches on every Gerrit node; these are not
cluster-wide quotas.

Site-funded limits
------------------

Site mode adds at most four concurrent shared-credential provider calls and
rolling 60-minute request/token admission. Defaults are:

```
[plugin "ai-review-agent-chatgpt"]
  siteMaxRequestsPerHour = 100
  siteMaxRequestsPerUserPerHour = 10
  siteMaxTokensPerHour = 42000000
  siteMaxTokensPerUserPerHour = 4200000
```

All four values must be positive. Each token ceiling must cover at least one
maximum review reservation. Before an outbound Responses call, the plugin
atomically reserves a conservative upper bound based on the maximum UTF-8 input,
instructions overhead, and the 4,096-output-token cap. A completed response
reconciles that reservation with bounded, non-negative `usage.total_tokens`;
missing or malformed usage keeps the conservative reservation and does not
discard a valid review. Failed or timed-out attempts also keep their
reservation. Model discovery does not consume a review quota, but it is
single-flight per credential, cached, concurrency-limited, and circuit-limited.

Site-funded HTTP calls are not retried internally, so one admitted logical
review creates at most one outbound Responses attempt. Backward-compatible
per-user calls retain up to two bounded retries for 429/502/503/504 responses.
In site mode, provider HTTP 429/5xx failures open a shared exponential circuit
from five seconds to five minutes, honoring bounded `Retry-After` advice.
Request-specific 4xx responses, malformed or incomplete successful responses,
and refusals do not open the shared circuit. Provider 401/403 responses latch a
credential fault until the site key changes or the plugin reloads.

These quotas, the circuit, caches, and concurrency bounds are per JVM and reset
on plugin reload. Multi-primary operators must divide desired aggregate limits
across nodes. Use a dedicated OpenAI Project's own rate, spend, and alerting
controls as the authoritative organization-wide guardrail.

A monotonic 105-second backend deadline covers model discovery, context
construction, final revision revalidation, and the OpenAI request. Deadline
checks occur around Gerrit file/diff reads and immediately before outbound work.
The browser allows 180 seconds overall but starts the review POST only with at
least 115 seconds left, leaving delivery margin beyond the server deadline.

GPT-5.6 requests use `reasoning.effort: low` within the 4,096-output-token cap.
Only completed Responses are accepted; incomplete output and refusals become
fixed, non-content-bearing errors.

OpenAI data controls
--------------------

Responses are requested with `store: false`. This prevents storage for later API
retrieval, but is not by itself a guarantee of zero safety or abuse-monitoring
retention. Review the current OpenAI data-control terms before enabling the
plugin for sensitive repositories.

The plugin logs numeric usage at INFO with credential source and allow-listed
model only. It does not log API keys, credential fingerprints, prompts, diffs,
repository paths, questions, or generated review text.
