// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.annotations.PluginName;
import com.google.gerrit.server.securestore.SecureStore;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Optional;

/** Stores API keys in Gerrit's secure-store abstraction without exposing them through REST. */
@Singleton
public class ApiKeyStore {
  static final int MAX_API_KEY_CHARACTERS = 1024;
  private static final String SECTION = "plugin";
  private static final String KEY_NAME = "apiKey";

  private final SecureStore secureStore;
  private final String pluginName;

  @Inject
  ApiKeyStore(SecureStore secureStore, @PluginName String pluginName) {
    this.secureStore = secureStore;
    this.pluginName = pluginName;
  }

  public synchronized Optional<String> get(Account.Id accountId) {
    String value = secureStore.get(SECTION, subsection(accountId), KEY_NAME);
    if (value == null || value.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(validated(value));
    } catch (IllegalArgumentException ignored) {
      return Optional.empty();
    }
  }

  public synchronized void put(Account.Id accountId, String apiKey) {
    if (apiKey == null || apiKey.isBlank()) {
      throw new IllegalArgumentException("API key must be present and non-empty");
    }
    secureStore.set(SECTION, subsection(accountId), KEY_NAME, validated(apiKey));
  }

  private static String validated(String apiKey) {
    String normalized = apiKey.trim();
    if (normalized.length() > MAX_API_KEY_CHARACTERS) {
      throw new IllegalArgumentException("API key exceeds the character limit");
    }
    if (normalized.chars().anyMatch(character -> character < 0x21 || character > 0x7e)) {
      throw new IllegalArgumentException("API key contains unsupported characters");
    }
    return normalized;
  }

  public synchronized void delete(Account.Id accountId) {
    secureStore.unset(SECTION, subsection(accountId), KEY_NAME);
  }

  private String subsection(Account.Id accountId) {
    return pluginName + ".account." + accountId.get();
  }
}
