// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.server.securestore.SecureStore;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ApiKeyStoreTest {
  private static final String PLUGIN_NAME = "ai-review-agent-chatgpt";
  private static final Account.Id ACCOUNT_ID = Account.id(1000123);

  private SecureStore secureStore;
  private ApiKeyStore keyStore;

  @BeforeEach
  void setUp() {
    secureStore = Mockito.mock(SecureStore.class);
    keyStore = new ApiKeyStore(secureStore, PLUGIN_NAME);
  }

  @Test
  void storesKeyInAnAccountScopedSecureStoreEntry() {
    keyStore.put(ACCOUNT_ID, "  sk-test-secret  ");

    verify(secureStore)
        .set("plugin", "ai-review-agent-chatgpt.account.1000123", "apiKey", "sk-test-secret");
  }

  @Test
  void retrievesAccountScopedKeyWithoutExposingOtherAccounts() {
    when(secureStore.get(
            "plugin", "ai-review-agent-chatgpt.account.1000123", "apiKey"))
        .thenReturn("sk-account-one");

    assertEquals(Optional.of("sk-account-one"), keyStore.get(ACCOUNT_ID));
    assertFalse(keyStore.get(Account.id(1000999)).isPresent());
  }

  @Test
  void treatsAnUnsafeManuallyStoredValueAsUnconfigured() {
    when(secureStore.get(
            "plugin", "ai-review-agent-chatgpt.account.1000123", "apiKey"))
        .thenReturn("sk-value\r\nInjected: value");

    assertFalse(keyStore.get(ACCOUNT_ID).isPresent());
  }

  @Test
  void deletesOnlyTheRequestedAccountsKey() {
    keyStore.delete(ACCOUNT_ID);

    verify(secureStore).unset("plugin", "ai-review-agent-chatgpt.account.1000123", "apiKey");
  }

  @Test
  void rejectsControlCharactersBeforeTheyCanReachAnHttpHeader() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () -> keyStore.put(ACCOUNT_ID, "sk-safe-prefix\r\nInjected: secret"));

    assertEquals("API key contains unsupported characters", error.getMessage());
    verifyNoInteractions(secureStore);
  }

  @Test
  void rejectsUnreasonablyLargeKeysBeforePersistingThem() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () -> keyStore.put(ACCOUNT_ID, "s".repeat(ApiKeyStore.MAX_API_KEY_CHARACTERS + 1)));

    assertEquals("API key exceeds the character limit", error.getMessage());
    verifyNoInteractions(secureStore);
  }
}
