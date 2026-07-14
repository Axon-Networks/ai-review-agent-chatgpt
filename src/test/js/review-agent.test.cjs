// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
'use strict';

const assert = require('node:assert/strict');
const path = require('node:path');

const PROFILE_ELEMENT = 'gr-ai-review-agent-chatgpt-profile';
const PLUGIN_NAME = 'ai-review-agent-chatgpt';
const credentialsEndpoint = `/accounts/self/${PLUGIN_NAME}~credentials`;
const modelsEndpoint = `/accounts/self/${PLUGIN_NAME}~models`;
const changeModelsEndpoint = `/changes/7/${PLUGIN_NAME}~models`;

class FakeElement {
  constructor() {
    this.disabled = false;
    this.hidden = false;
    this.textContent = '';
    this.value = '';
    this.listeners = new Map();
  }

  addEventListener(type, listener) {
    const listeners = this.listeners.get(type) ?? [];
    listeners.push(listener);
    this.listeners.set(type, listeners);
  }
}

class FakeShadowRoot {
  constructor() {
    this.elements = new Map();
    this.renderCount = 0;
  }

  set innerHTML(_value) {
    this.renderCount += 1;
    this.elements = new Map([
      ['#key-form', new FakeElement()],
      ['#api-key', new FakeElement()],
      ['button[type="submit"]', new FakeElement()],
      ['#delete-key', new FakeElement()],
      ['#status', new FakeElement()],
    ]);
  }

  hasChildNodes() {
    return this.elements.size > 0;
  }

  querySelector(selector) {
    const element = this.elements.get(selector);
    assert.ok(element, `unexpected selector: ${selector}`);
    return element;
  }
}

global.HTMLElement = class {
  attachShadow() {
    this.shadowRoot = new FakeShadowRoot();
    return this.shadowRoot;
  }
};

global.customElements = {
  values: new Map(),
  get(name) {
    return this.values.get(name);
  },
  define(name, value) {
    this.values.set(name, value);
  },
};

let confirmResult = true;
global.window = {confirm: () => confirmResult};

let provider;
let registeredProfile;
let modelsMode = 'success';
let credentialsConfigured = true;
let credentialStatusOverride;
let modelsDeferred;
let reviewResult = {text: 'Review result'};
let putFailure = false;
let deleteFailure = false;
const requests = {get: [], post: [], put: [], delete: []};

function successfulModels() {
  return {
    configured: true,
    models: ['gpt-4.1', 'gpt-5.6'],
    default_model: 'gpt-5.6',
  };
}

const rest = {
  async get(url) {
    requests.get.push(url);
    if (url === modelsEndpoint || url === changeModelsEndpoint) {
      if (modelsMode === 'deferred') return modelsDeferred.promise;
      if (modelsMode === 'error') {
        return {error: {status_code: 429, message: 'Model lookup throttled'}};
      }
      return successfulModels();
    }
    if (url === credentialsEndpoint) {
      return credentialStatusOverride ?? {configured: credentialsConfigured};
    }
    throw new Error(`Unexpected GET ${url}`);
  },

  async post(url, payload) {
    requests.post.push({url, payload});
    return reviewResult;
  },

  async put(url, payload) {
    requests.put.push({url, payload});
    if (putFailure) throw new Error('save failed');
    credentialsConfigured = true;
    return {configured: true};
  },

  async delete(url) {
    requests.delete.push(url);
    if (deleteFailure) throw new Error('delete failed');
    credentialsConfigured = false;
  },
};

global.Gerrit = {
  install(callback) {
    callback({
      restApi: () => rest,
      getPluginName: () => PLUGIN_NAME,
      registerCustomComponent(endpoint, elementName) {
        registeredProfile = {endpoint, elementName};
      },
      aiCodeReview() {
        return {
          register(value) {
            assert.equal(provider, undefined, 'provider must register exactly once');
            provider = value;
          },
        };
      },
    });
  },
};

require(path.resolve('src/main/resources/static/review-agent.js'));

const request = {
  prompt: 'Review this change',
  conversation_id: 'conversation-1',
  turn_index: 0,
  regeneration_index: 0,
  model_name: 'gpt-5.6',
  action: {id: 'help-review'},
  change: {
    _number: 7,
    current_revision: 'deadbeefcafebabe',
    project: 'example/project',
    branch: 'main',
    subject: 'Improve the review agent',
  },
  files: [
    {path: 'z.js', status: 'M'},
    {path: '/COMMIT_MSG', status: 'A'},
    {path: 'image.png', status: 'A'},
    {path: 'a.js', status: 'M'},
  ],
};

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return {promise, resolve, reject};
}

function flush() {
  return new Promise(resolve => setImmediate(resolve));
}

function invokeChat(overrides = {}) {
  return new Promise(resolve => {
    const calls = {response: 0, error: 0, done: 0};
    provider.chat(
      {
        ...request,
        ...overrides,
        change: {...request.change, ...(overrides.change ?? {})},
      },
      {
        emitResponse(response) {
          calls.response += 1;
          calls.value = response;
        },
        emitError(message) {
          calls.error += 1;
          calls.value = message;
        },
        done() {
          calls.done += 1;
          setImmediate(() => resolve(calls));
        },
      }
    );
  });
}

async function testDeadlineCoversModelLoading() {
  modelsMode = 'deferred';
  modelsDeferred = deferred();
  const originalSetTimeout = global.setTimeout;
  const originalClearTimeout = global.clearTimeout;
  global.setTimeout = callback => originalSetTimeout(callback, 0);
  global.clearTimeout = handle => originalClearTimeout(handle);

  const beforePosts = requests.post.length;
  let result;
  try {
    result = await Promise.race([
      invokeChat({model_name: ''}),
      new Promise((_, reject) =>
        originalSetTimeout(
          () => reject(new Error('chat did not apply its deadline to model loading')),
          100
        )
      ),
    ]);
  } finally {
    global.setTimeout = originalSetTimeout;
    global.clearTimeout = originalClearTimeout;
  }

  assert.equal(result.response, 0);
  assert.equal(result.error, 1);
  assert.equal(result.done, 1);
  assert.match(result.value, /timed out/i);
  assert.equal(requests.post.length, beforePosts);

  modelsDeferred.resolve(successfulModels());
  await flush();
  await flush();
  assert.equal(
    requests.post.length,
    beforePosts,
    'an expired model lookup must not start a late review POST'
  );
  modelsMode = 'success';
}

async function testModels() {
  modelsMode = 'error';
  await assert.rejects(provider.getModels(request.change), /Rate limit.*Model lookup throttled/i);

  modelsMode = 'success';
  const modelInfo = await provider.getModels(request.change);
  assert.equal(requests.get.at(-1), changeModelsEndpoint);
  assert.equal(modelInfo.default_model_id, 'gpt-5.6');
  assert.deepEqual(
    modelInfo.models.map(model => model.model_id),
    ['gpt-4.1', 'gpt-5.6']
  );
  assert.equal(
    modelInfo.custom_actions,
    undefined,
    'actions must be returned only by getActions to avoid duplicate splash cards'
  );
  const getsBeforeActions = requests.get.length;
  const actionInfo = await provider.getActions(request.change);
  assert.equal(requests.get.length, getsBeforeActions + 1);
  assert.equal(requests.get.at(-1), changeModelsEndpoint);
  assert.deepEqual(
    actionInfo.actions.map(action => action.id),
    ['free-chat', 'summarize', 'help-review']
  );
}

async function testProfile() {
  const Profile = customElements.get(PROFILE_ELEMENT);
  assert.ok(Profile, 'profile custom element was not defined');
  const profile = new Profile();

  credentialsConfigured = true;
  profile.connectedCallback();
  assert.equal(profile.busy, true);
  assert.equal(profile.shadowRoot.querySelector('#api-key').disabled, true);
  await flush();
  assert.equal(profile.shadowRoot.renderCount, 1);
  assert.equal(
    profile.shadowRoot.querySelector('#status').textContent,
    'An API key is configured.'
  );
  assert.equal(profile.shadowRoot.querySelector('#api-key').disabled, false);

  profile.connectedCallback();
  await flush();
  assert.equal(profile.shadowRoot.renderCount, 1, 'reconnect must not render twice');
  assert.equal(
    profile.shadowRoot.querySelector('#key-form').listeners.get('submit').length,
    1,
    'reconnect must not attach duplicate handlers'
  );

  const input = profile.shadowRoot.querySelector('#api-key');
  input.value = 'sk-secret-success';
  const setPromise = profile.setKey({preventDefault() {}});
  assert.equal(input.value, '', 'API key must be cleared before the PUT settles');
  assert.equal(profile.busy, true);
  await setPromise;
  assert.deepEqual(requests.put.at(-1), {
    url: credentialsEndpoint,
    payload: {api_key: 'sk-secret-success'},
  });
  assert.equal(profile.shadowRoot.querySelector('#status').textContent, 'API key saved.');
  assert.equal(profile.busy, false);

  putFailure = true;
  input.value = 'sk-secret-failure';
  await profile.setKey({preventDefault() {}});
  assert.equal(input.value, '', 'API key must remain cleared after PUT failure');
  assert.equal(
    profile.shadowRoot.querySelector('#status').textContent,
    'Could not save the API key.'
  );
  assert.equal(profile.busy, false);
  putFailure = false;

  confirmResult = true;
  await profile.deleteKey();
  assert.equal(requests.delete.at(-1), credentialsEndpoint);
  assert.equal(profile.shadowRoot.querySelector('#status').textContent, 'API key deleted.');
  assert.equal(profile.configured, false);
  assert.equal(profile.shadowRoot.querySelector('#delete-key').disabled, true);

  profile.configured = true;
  deleteFailure = true;
  await profile.deleteKey();
  assert.equal(
    profile.shadowRoot.querySelector('#status').textContent,
    'Could not delete the API key.'
  );
  assert.equal(profile.busy, false);
  deleteFailure = false;
}

async function testSiteManagedProfile() {
  const Profile = customElements.get(PROFILE_ELEMENT);
  const profile = new Profile();
  credentialStatusOverride = {
    configured: true,
    credential_mode: 'site',
    credential_source: 'site',
    user_credentials_allowed: false,
    authorized: true,
  };

  profile.connectedCallback();
  await flush();

  assert.equal(profile.shadowRoot.querySelector('#key-form').hidden, true);
  assert.equal(profile.shadowRoot.querySelector('#api-key').disabled, true);
  assert.equal(
    profile.shadowRoot.querySelector('#status').textContent,
    'A site-managed OpenAI credential is available.'
  );

  const putsBefore = requests.put.length;
  const deletesBefore = requests.delete.length;
  profile.shadowRoot.querySelector('#api-key').value = 'sk-must-not-be-sent';
  await profile.setKey({preventDefault() {}});
  await profile.deleteKey();
  assert.equal(requests.put.length, putsBefore);
  assert.equal(requests.delete.length, deletesBefore);

  credentialStatusOverride = {
    configured: false,
    credential_mode: 'site',
    credential_source: 'none',
    user_credentials_allowed: false,
    authorized: false,
  };
  await profile.refreshStatus();
  assert.equal(
    profile.shadowRoot.querySelector('#status').textContent,
    'Site-managed OpenAI access is not granted to your account.'
  );
  credentialStatusOverride = undefined;
}

async function testReviewPayload() {
  const oversizedQuestion = 'Q'.repeat(20_000);
  const getsBefore = requests.get.length;
  const success = await invokeChat({prompt: oversizedQuestion});
  assert.equal(success.response, 1);
  assert.equal(success.error, 0);
  assert.equal(success.done, 1);
  assert.equal(success.value.response_parts[0].text, 'Review result');
  assert.equal(requests.get.length, getsBefore + 1);
  assert.equal(requests.get.at(-1), changeModelsEndpoint);

  const posted = requests.post.at(-1);
  assert.match(posted.url, /\/changes\/7\/ai-review-agent-chatgpt~review$/);
  assert.deepEqual(Object.keys(posted.payload).sort(), ['model', 'question', 'revision']);
  assert.equal(posted.payload.model, 'gpt-5.6');
  assert.equal(posted.payload.revision, 'deadbeefcafebabe');
  assert.equal(posted.payload.question.length, 16_000);
  assert.match(posted.payload.question, /^Q+/);
  assert.equal(
    requests.get.some(url => /\/diff(?:\?|$)/.test(url)),
    false,
    'the browser must never fetch file diffs'
  );
}

async function testReviewErrorsAndCompletion() {
  reviewResult = {error: {status_code: 429, message: '[rate_limit] Slow down'}};
  const failure = await invokeChat();
  assert.equal(failure.response, 0);
  assert.equal(failure.error, 1);
  assert.equal(failure.done, 1);
  assert.match(failure.value, /Rate limit/i);

  reviewResult = {text: 'Review result'};
  const beforePosts = requests.post.length;
  const missingRevision = await invokeChat({change: {current_revision: ''}});
  assert.equal(missingRevision.response, 0);
  assert.equal(missingRevision.error, 1);
  assert.equal(missingRevision.done, 1);
  assert.match(missingRevision.value, /revision/i);
  assert.equal(requests.post.length, beforePosts);
}

(async () => {
  assert.ok(provider, 'native AI provider was not registered');
  assert.deepEqual(registeredProfile, {
    endpoint: 'profile',
    elementName: PROFILE_ELEMENT,
  });

  await testDeadlineCoversModelLoading();
  await testModels();
  await testProfile();
  await testSiteManagedProfile();
  await testReviewPayload();
  await testReviewErrorsAndCompletion();

  process.stdout.write('review-agent frontend tests passed\n');
})().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
