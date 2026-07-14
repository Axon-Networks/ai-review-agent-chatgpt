// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
(function () {
  'use strict';

  const PROFILE_ELEMENT = 'gr-ai-review-agent-chatgpt-profile';
  const ACTION_FREE_CHAT = 1;
  const ACTION_SUMMARIZE = 8;
  const ACTION_HELP_REVIEW = 10;
  const OPENAI_DOCUMENTATION = 'https://platform.openai.com/api-keys';

  const LIMITS = Object.freeze({
    maxUserPromptChars: 16_000,
    // The server enforces 105 seconds end-to-end. Keep enough browser-side
    // budget for that deadline plus network and response-delivery overhead.
    timeoutMs: 180_000,
    minimumPostWindowMs: 115_000,
  });

  const ACTIONS = Object.freeze({
    actions: [
      {
        action_type: ACTION_FREE_CHAT,
        id: 'free-chat',
        display_text: 'Ask about this change',
        hover_text: 'Ask a free-form question about the current patch set',
      },
      {
        action_type: ACTION_SUMMARIZE,
        id: 'summarize',
        display_text: 'Summarize change',
        initial_user_prompt: 'Summarize this change for a code reviewer.',
        enable_send_without_input: true,
        enable_splash_page_card: true,
      },
      {
        action_type: ACTION_HELP_REVIEW,
        id: 'help-review',
        display_text: 'Help me review',
        initial_user_prompt:
          'Review this change for correctness, security, maintainability, and missing tests.',
        enable_send_without_input: true,
        enable_splash_page_card: true,
      },
    ],
    default_action_id: 'free-chat',
  });

  function clip(value, limit, marker = '\n[truncated]\n') {
    const text = String(value ?? '');
    if (text.length <= limit) return text;
    const bodyLimit = Math.max(0, limit - marker.length);
    let body = text.slice(0, bodyLimit);
    if (/[\uD800-\uDBFF]$/.test(body)) body = body.slice(0, -1);
    return body + marker.slice(0, limit - body.length);
  }

  function once(callback) {
    let called = false;
    return () => {
      if (called) return;
      called = true;
      callback();
    };
  }

  function withDeadline(work, timeoutMs) {
    const expiresAt = Date.now() + timeoutMs;
    const timeoutError = new Error('The AI request timed out.');
    let expired = false;
    let timer;
    const timeout = new Promise((_, reject) => {
      timer = setTimeout(() => {
        expired = true;
        reject(timeoutError);
      }, timeoutMs);
    });
    const deadline = Object.freeze({
      assertActive() {
        if (expired || Date.now() >= expiresAt) {
          expired = true;
          throw timeoutError;
        }
      },
      remainingMs() {
        this.assertActive();
        return Math.max(0, expiresAt - Date.now());
      },
    });
    const operation = Promise.resolve().then(() => work(deadline));
    return Promise.race([operation, timeout]).finally(() => clearTimeout(timer));
  }

  function safeError(error, fallback = 'The AI request failed.') {
    if (!(error instanceof Error) || !error.message) return fallback;
    return clip(
      error.message
        .replace(/Bearer\s+\S+/gi, 'Bearer [redacted]')
        .replace(/\bsk-[A-Za-z0-9_-]{8,}\b/g, '[redacted API key]'),
      400,
      '…'
    );
  }

  function chatResponse(text) {
    return {
      response_parts: [{id: 0, text}],
      references: [],
      citations: [],
      timestamp_millis: Date.now(),
    };
  }

  function upstreamError(error) {
    const status = Number(error?.status_code ?? error?.statusCode ?? 0);
    const message = safeError(
      new Error(String(error?.message ?? 'OpenAI request failed')),
      'OpenAI request failed'
    );
    if (status === 429) {
      return new Error(`Rate limit: ${message}`);
    }
    return new Error(`OpenAI error${status ? ` (HTTP ${status})` : ''}: ${message}`);
  }

  Gerrit.install(plugin => {
    const rest = plugin.restApi();
    const pluginName = encodeURIComponent(plugin.getPluginName());
    const credentialsEndpoint = `/accounts/self/${pluginName}~credentials`;
    const modelsEndpoint = `/accounts/self/${pluginName}~models`;
    let defaultModel = '';

    async function loadModels(change) {
      const changeNumber = change?._number;
      const endpoint =
        Number.isSafeInteger(changeNumber) && changeNumber > 0
          ? `/changes/${encodeURIComponent(String(changeNumber))}/${pluginName}~models`
          : modelsEndpoint;
      const result = await rest.get(endpoint);
      if (result?.error) throw upstreamError(result.error);
      const modelIds = Array.isArray(result?.models)
        ? result.models.filter(model => typeof model === 'string')
        : [];
      defaultModel =
        typeof result?.default_model === 'string' && result.default_model
          ? result.default_model
          : modelIds[0] ?? '';
      return {
        models: modelIds.map(model => ({
          model_id: model,
          short_text: 'ChatGPT',
          full_display_text: `ChatGPT (${model})`,
        })),
        default_model_id: defaultModel,
        documentation_url: OPENAI_DOCUMENTATION,
      };
    }

    class ChatGptProfile extends HTMLElement {
      constructor() {
        super();
        this.busy = false;
        this.configured = undefined;
        this.credentialMode = 'per_user';
        this.userCredentialsAllowed = true;
        this.refreshing = undefined;
        this.attachShadow({mode: 'open'});
      }

      connectedCallback() {
        if (!this.shadowRoot.hasChildNodes()) this.render();
        if (this.refreshing) return;
        this.setBusy(true);
        this.refreshing = this.refreshStatus().finally(() => {
          this.refreshing = undefined;
        });
      }

      render() {
        this.shadowRoot.innerHTML = `
          <style>
            :host { display: block; margin: 16px 0; }
            section { border: 1px solid var(--border-color, #dadce0); border-radius: 8px; padding: 16px; }
            h3 { margin: 0 0 8px; }
            p { margin: 8px 0; }
            form { display: flex; flex-wrap: wrap; gap: 8px; align-items: end; }
            label { display: grid; gap: 4px; min-width: min(420px, 100%); }
            input { box-sizing: border-box; min-height: 34px; padding: 6px 8px; }
            button { min-height: 34px; }
            #status { min-height: 1.4em; }
          </style>
          <section aria-labelledby="chatgpt-key-title">
            <h3 id="chatgpt-key-title">ChatGPT API key</h3>
            <p>The key is write-only. Gerrit never returns it to this page.</p>
            <form id="key-form">
              <label>OpenAI API key
                <input id="api-key" type="password" autocomplete="new-password"
                       spellcheck="false" required aria-describedby="status">
              </label>
              <button type="submit">Set key</button>
              <button id="delete-key" type="button">Delete key</button>
            </form>
            <p id="status" role="status" aria-live="polite">Checking key status…</p>
          </section>`;
        this.shadowRoot
          .querySelector('#key-form')
          .addEventListener('submit', event => void this.setKey(event));
        this.shadowRoot
          .querySelector('#delete-key')
          .addEventListener('click', () => void this.deleteKey());
      }

      setBusy(busy) {
        this.busy = busy;
        const controlsDisabled = busy || !this.userCredentialsAllowed;
        this.shadowRoot.querySelector('#api-key').disabled = controlsDisabled;
        this.shadowRoot.querySelector('button[type="submit"]').disabled =
          controlsDisabled;
        this.shadowRoot.querySelector('#delete-key').disabled =
          controlsDisabled || this.configured === false;
      }

      setStatus(message) {
        this.shadowRoot.querySelector('#status').textContent = message;
      }

      async refreshStatus() {
        try {
          const status = await rest.get(credentialsEndpoint);
          this.configured = status?.configured === true;
          this.credentialMode =
            status?.credential_mode === 'site' ? 'site' : 'per_user';
          this.userCredentialsAllowed =
            this.credentialMode !== 'site' &&
            status?.user_credentials_allowed !== false;
          this.shadowRoot.querySelector('#key-form').hidden =
            !this.userCredentialsAllowed;
          if (this.credentialMode === 'site') {
            if (status?.authorized === false) {
              this.setStatus(
                'Site-managed OpenAI access is not granted to your account.'
              );
            } else if (this.configured) {
              this.setStatus('A site-managed OpenAI credential is available.');
            } else {
              this.setStatus(
                'The site-managed OpenAI credential is not configured; contact an administrator.'
              );
            }
          } else {
            this.setStatus(
              this.configured
                ? 'An API key is configured.'
                : 'No API key is configured.'
            );
          }
        } catch (_) {
          this.configured = undefined;
          this.setStatus('API key status is unavailable.');
        } finally {
          this.setBusy(false);
        }
      }

      async setKey(event) {
        event.preventDefault();
        if (this.busy || !this.userCredentialsAllowed) return;
        const input = this.shadowRoot.querySelector('#api-key');
        let apiKey = input.value;
        input.value = '';
        if (!apiKey) {
          this.setStatus('Enter an API key.');
          return;
        }
        this.setBusy(true);
        this.setStatus('Saving API key…');
        try {
          const status = await rest.put(credentialsEndpoint, {api_key: apiKey});
          this.configured = status?.configured === true;
          this.setStatus('API key saved.');
        } catch (_) {
          this.setStatus('Could not save the API key.');
        } finally {
          apiKey = '';
          this.setBusy(false);
        }
      }

      async deleteKey() {
        if (
          this.busy ||
          !this.userCredentialsAllowed ||
          !window.confirm('Delete your ChatGPT API key?')
        )
          return;
        this.setBusy(true);
        this.setStatus('Deleting API key…');
        try {
          await rest.delete(credentialsEndpoint);
          this.configured = false;
          this.setStatus('API key deleted.');
        } catch (_) {
          this.setStatus('Could not delete the API key.');
        } finally {
          this.setBusy(false);
        }
      }
    }

    if (!customElements.get(PROFILE_ELEMENT)) {
      customElements.define(PROFILE_ELEMENT, ChatGptProfile);
    }
    plugin.registerCustomComponent('profile', PROFILE_ELEMENT);

    const provider = {
      supports_add_context: false,
      supports_history: false,
      supports_more_menu: false,
      supports_this_change: true,

      getModels: loadModels,
      getActions: async change => {
        const available = await loadModels(change);
        return available.models.length
          ? ACTIONS
          : {actions: [], default_action_id: ''};
      },

      chat(request, listener) {
        const done = once(() => listener.done());
        let responseStarted = false;
        void (async () => {
          try {
            const raw = await withDeadline(async deadline => {
              const changeNumber = request?.change?._number;
              if (!Number.isSafeInteger(changeNumber) || changeNumber <= 0) {
                throw new Error('The change number is unavailable.');
              }
              const revision = request?.change?.current_revision;
              if (typeof revision !== 'string' || !revision) {
                throw new Error('The current revision is unavailable.');
              }
              await loadModels(request?.change);
              deadline.assertActive();

              const model = request?.model_name || defaultModel;
              if (!model) {
                throw new Error(
                  'Configure an OpenAI API key and select a model first.'
                );
              }
              const question = clip(request?.prompt, LIMITS.maxUserPromptChars);
              const endpoint =
                `/changes/${encodeURIComponent(String(changeNumber))}/` +
                `${pluginName}~review`;

              deadline.assertActive();
              if (deadline.remainingMs() < LIMITS.minimumPostWindowMs) {
                throw new Error(
                  'The review context could not be prepared within the request deadline.'
                );
              }
              return rest.post(endpoint, {model, question, revision});
            }, LIMITS.timeoutMs);

            if (raw?.error) throw upstreamError(raw.error);
            if (typeof raw?.text !== 'string' || !raw.text) {
              throw new Error('The AI backend returned no review text.');
            }
            responseStarted = true;
            listener.emitResponse(chatResponse(raw.text));
          } catch (error) {
            if (!responseStarted) {
              try {
                listener.emitError(safeError(error));
              } catch (_) {
                // Gerrit's listener failed; completion still runs below.
              }
            }
          } finally {
            try {
              done();
            } catch (_) {
              // Completion was still invoked exactly once.
            }
          }
        })();
      },
    };

    plugin.aiCodeReview().register(provider);
  });
})();
