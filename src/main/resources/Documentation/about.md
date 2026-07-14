About
=====

This plugin connects Gerrit 3.14.1's native Review Agent panel directly to the
OpenAI Responses API.

It is a single Java plugin JAR containing the REST backend, per-user or
site-managed key selection, OpenAI client, Gerrit authorization checks, and the
small JavaScript bridge required by Gerrit's native browser API.

All repository diff context is constructed by the Java backend from the exact
authorized patch set. The browser sends only the selected model, user question,
and expected revision.

The plugin does not require Groovy, `ai-review-agent-provider`, `secure-config`,
or a separate ChatGPT script.
