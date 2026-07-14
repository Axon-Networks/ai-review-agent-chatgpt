REST API
========

All endpoints require an authenticated, non-impersonated user. Credential and
model endpoints are restricted to the caller's own account.

Get credential status
---------------------

`GET /a/accounts/self/ai-review-agent-chatgpt~credentials`

Response:

```
200 OK
{"configured":true}
```

The API key is never returned.

Set credential
--------------

`PUT /a/accounts/self/ai-review-agent-chatgpt~credentials`

Request:

```
{"api_key":"sk-..."}
```

Response:

```
200 OK
{"configured":true}
```

An empty, oversized, whitespace-containing, non-ASCII, or control-character key
returns `400 Bad Request`.

Delete credential
-----------------

`DELETE /a/accounts/self/ai-review-agent-chatgpt~credentials`

Returns `204 No Content`.

List models
-----------

`GET /a/accounts/self/ai-review-agent-chatgpt~models`

Response:

```
200 OK
{
  "configured": true,
  "models": ["gpt-4.1", "gpt-5.6"],
  "default_model": "gpt-5.6",
  "max_prompt_characters": 100000
}
```

Only exact model IDs present in the plugin's built-in Responses-compatible
allow-list, the optional site subset, and the account's discovered model list
are exposed. If OpenAI model discovery fails, the response has an empty model
list and an `error` object containing a safe status code and message. A
concurrent request for the same account or exhausted global capacity returns
`429 Too Many Requests`. Failed upstream operations also apply a bounded,
account-local retry cooldown.

Request review
--------------

`POST /a/changes/{change-id}/ai-review-agent-chatgpt~review`

Request:

```
{
  "model": "gpt-5.6",
  "question": "Review this change for correctness and missing tests.",
  "revision": "0123456789abcdef0123456789abcdef01234567"
}
```

`revision` must be the exact current patch-set commit SHA. The server verifies it,
then obtains metadata and bounded diffs directly from Gerrit, and verifies it
again immediately before outbound work; clients cannot supply repository
context. One 105-second server deadline covers model discovery, diff
construction, revalidation, and the OpenAI request.

Success response:

```
200 OK
{"text":"AI-generated review","error":null}
```

An upstream OpenAI error is represented without exposing credentials:

```
200 OK
{
  "text": null,
  "error": {
    "status_code": 429,
    "message": "[rate_limit] Slow down"
  }
}
```

Other failures:

* `400 Bad Request` for an invalid model, blank question, or oversized question
* `403 Forbidden` when authentication or `aiReview` authorization fails
* `409 Conflict` when no API key is configured, the revision is stale, context
  cannot be built, or the change is private
* `429 Too Many Requests` when the per-account or global OpenAI concurrency bound
  is already occupied
* a structured `422` error when OpenAI declines the request
* a structured `502` error when OpenAI returns an incomplete or malformed
  Response

Concurrency and cooldown bounds are per Gerrit JVM/plugin instance, not
cluster-wide in a multi-primary deployment.
