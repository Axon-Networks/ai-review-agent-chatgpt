// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Objects;
import java.util.Optional;

/** Resolves exactly one credential source; it never falls back after selection or failure. */
@Singleton
final class OpenAiCredentialProvider {
  enum Source {
    PER_USER("per_user"),
    SITE("site");

    private final String wireName;

    Source(String wireName) {
      this.wireName = wireName;
    }

    String wireName() {
      return wireName;
    }
  }

  record CacheIdentity(Source source, Account.Id accountId) {
    CacheIdentity {
      Objects.requireNonNull(source, "source");
      if (source == Source.PER_USER) {
        Objects.requireNonNull(accountId, "accountId");
      } else if (accountId != null) {
        throw new IllegalArgumentException("site cache identity must not contain an account");
      }
    }
  }

  /** Secret-bearing value with an intentionally redacted {@link #toString()}. */
  static final class Credential {
    private final String apiKey;
    private final Source source;
    private final CacheIdentity cacheIdentity;

    private Credential(String apiKey, Source source, CacheIdentity cacheIdentity) {
      this.apiKey = Objects.requireNonNull(apiKey, "apiKey");
      this.source = Objects.requireNonNull(source, "source");
      this.cacheIdentity = Objects.requireNonNull(cacheIdentity, "cacheIdentity");
    }

    String apiKey() {
      return apiKey;
    }

    Source source() {
      return source;
    }

    CacheIdentity cacheIdentity() {
      return cacheIdentity;
    }

    boolean shared() {
      return source == Source.SITE;
    }

    @Override
    public String toString() {
      return "Credential[source=" + source.wireName() + ", apiKey=[redacted]]";
    }
  }

  private final ApiKeyStore keyStore;
  private final PluginSettings settings;

  @Inject
  OpenAiCredentialProvider(ApiKeyStore keyStore, PluginSettings settings) {
    this.keyStore = Objects.requireNonNull(keyStore, "keyStore");
    this.settings = Objects.requireNonNull(settings, "settings");
  }

  Optional<Credential> get(Account.Id accountId) {
    Objects.requireNonNull(accountId, "accountId");
    if (settings.usesSiteCredential()) {
      return keyStore
          .getSite()
          .map(key -> new Credential(key, Source.SITE, new CacheIdentity(Source.SITE, null)));
    }
    return keyStore
        .get(accountId)
        .map(
            key ->
                new Credential(
                    key, Source.PER_USER, new CacheIdentity(Source.PER_USER, accountId)));
  }

  CacheIdentity cacheIdentity(Account.Id accountId) {
    return settings.usesSiteCredential()
        ? new CacheIdentity(Source.SITE, null)
        : new CacheIdentity(Source.PER_USER, accountId);
  }

  boolean userCredentialsAllowed() {
    return !settings.usesSiteCredential();
  }

  PluginSettings.CredentialMode mode() {
    return settings.credentialMode();
  }
}
