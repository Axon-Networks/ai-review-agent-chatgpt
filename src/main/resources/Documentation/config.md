Configuration
=============

No server-side configuration is required. Users configure their own OpenAI API
key from Gerrit's profile page. Sites can optionally restrict model IDs as
described below.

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

Reload the plugin after changing the list. Every configured value must be in the
built-in list; blank, misspelled, or unknown values are rejected during plugin
initialization. Site configuration cannot add a model that the plugin does not
already support. A requested model must be both listed by the account's OpenAI
credentials and allowed by site policy. Successful model discovery is cached
for five minutes without caching the API key itself. The cache is capped at 512
accounts and stores only an account ID, credential fingerprint, expiry, and
filtered model IDs.

AI Review permission
--------------------

Every review request checks the Gerrit `aiReview` permission on the change.
Gerrit 3.14.1 temporarily uses default-allow behavior when no `aiReview` rule is
present. An explicit allow-list can be configured in `All-Projects`:

```
[access "refs/heads/*"]
  aiReview = group AI Reviewers
```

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
