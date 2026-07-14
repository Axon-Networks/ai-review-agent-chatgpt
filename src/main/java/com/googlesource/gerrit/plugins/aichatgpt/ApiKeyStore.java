// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.annotations.PluginName;
import com.google.gerrit.server.securestore.SecureStore;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.Base64;
import java.util.Optional;

/** Stores API keys in Gerrit's secure-store abstraction without exposing them through REST. */
@Singleton
public class ApiKeyStore {
  static final int MAX_API_KEY_CHARACTERS = 1024;
  private static final String SECTION = "plugin";
  private static final String KEY_NAME = "apiKey";
  private static final String SAFETY_IDENTIFIER_KEY_NAME = "safetyIdentifierKey";
  private static final int SAFETY_IDENTIFIER_KEY_BYTES = 32;

  private final SecureStore secureStore;
  private final String pluginName;

  @Inject
  ApiKeyStore(SecureStore secureStore, @PluginName String pluginName) {
    this.secureStore = secureStore;
    this.pluginName = pluginName;
  }

  public synchronized Optional<String> get(Account.Id accountId) {
    String value = secureStore.get(SECTION, subsection(accountId), KEY_NAME);
    return validatedStoredValue(value);
  }

  /** Returns the administrator-managed site credential, if it is safely configured. */
  public synchronized Optional<String> getSite() {
    reloadIfOutdated();
    String value = secureStore.get(SECTION, pluginName, KEY_NAME);
    return validatedStoredValue(value);
  }

  /** Returns the independent 256-bit key used only for safety-identifier HMACs. */
  public synchronized Optional<byte[]> getSafetyIdentifierKey() {
    reloadIfOutdated();
    String encoded = secureStore.get(SECTION, pluginName, SAFETY_IDENTIFIER_KEY_NAME);
    if (encoded == null || encoded.isBlank()) {
      return Optional.empty();
    }
    try {
      byte[] decoded = Base64.getUrlDecoder().decode(encoded.trim());
      return decoded.length == SAFETY_IDENTIFIER_KEY_BYTES
          ? Optional.of(decoded.clone())
          : Optional.empty();
    } catch (IllegalArgumentException ignored) {
      return Optional.empty();
    }
  }

  private static Optional<String> validatedStoredValue(String value) {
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

  private void reloadIfOutdated() {
    if (secureStore.isOutdated()) {
      secureStore.reload();
    }
  }

  private String subsection(Account.Id accountId) {
    return pluginName + ".account." + accountId.get();
  }
}
