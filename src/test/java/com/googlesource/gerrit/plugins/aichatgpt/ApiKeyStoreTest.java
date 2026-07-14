// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.server.securestore.SecureStore;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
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
    when(secureStore.get("plugin", "ai-review-agent-chatgpt.account.1000123", "apiKey"))
        .thenReturn("sk-account-one");

    assertEquals(Optional.of("sk-account-one"), keyStore.get(ACCOUNT_ID));
    assertFalse(keyStore.get(Account.id(1000999)).isPresent());
  }

  @Test
  void retrievesSiteKeyFromThePluginSecureStoreEntry() {
    when(secureStore.get("plugin", "ai-review-agent-chatgpt", "apiKey"))
        .thenReturn("  sk-site-secret  ");

    assertEquals(Optional.of("sk-site-secret"), keyStore.getSite());
  }

  @Test
  void reloadsAnExternallyChangedSecureStoreBeforeReadingTheSiteKey() {
    when(secureStore.isOutdated()).thenReturn(true);
    when(secureStore.get("plugin", "ai-review-agent-chatgpt", "apiKey"))
        .thenReturn("sk-rotated-site-secret");

    assertEquals(Optional.of("sk-rotated-site-secret"), keyStore.getSite());

    InOrder order = Mockito.inOrder(secureStore);
    order.verify(secureStore).isOutdated();
    order.verify(secureStore).reload();
    order.verify(secureStore).get("plugin", "ai-review-agent-chatgpt", "apiKey");
  }

  @Test
  void treatsUnsafeSiteKeyAsUnconfigured() {
    when(secureStore.get("plugin", "ai-review-agent-chatgpt", "apiKey"))
        .thenReturn("sk-site\r\nInjected: value");

    assertFalse(keyStore.getSite().isPresent());
  }

  @Test
  void retrievesASeparateThirtyTwoByteSafetyIdentifierKey() {
    byte[] key = new byte[32];
    java.util.Arrays.fill(key, (byte) 7);
    when(secureStore.get("plugin", "ai-review-agent-chatgpt", "safetyIdentifierKey"))
        .thenReturn(Base64.getUrlEncoder().withoutPadding().encodeToString(key));

    assertArrayEquals(key, keyStore.getSafetyIdentifierKey().orElseThrow());
  }

  @Test
  void rejectsMalformedOrWrongSizedSafetyIdentifierKeys() {
    when(secureStore.get("plugin", "ai-review-agent-chatgpt", "safetyIdentifierKey"))
        .thenReturn(
            "not base64!", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[31]));

    assertTrue(keyStore.getSafetyIdentifierKey().isEmpty());
    assertTrue(keyStore.getSafetyIdentifierKey().isEmpty());
  }

  @Test
  void treatsAnUnsafeManuallyStoredValueAsUnconfigured() {
    when(secureStore.get("plugin", "ai-review-agent-chatgpt.account.1000123", "apiKey"))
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
