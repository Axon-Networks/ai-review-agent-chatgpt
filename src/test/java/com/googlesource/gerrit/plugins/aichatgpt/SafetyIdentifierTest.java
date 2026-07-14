// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SafetyIdentifierTest {
  @Test
  void siteModeProducesStableKeyedPseudonymsWithinTheResponsesLimit() {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.getSafetyIdentifierKey()).thenReturn(Optional.of(new byte[32]));
    SafetyIdentifier identifiers = new SafetyIdentifier(store, PluginSettings.siteDefaults());

    String first = identifiers.forAccount(Account.id(1000001)).orElseThrow();
    String repeated = identifiers.forAccount(Account.id(1000001)).orElseThrow();
    String second = identifiers.forAccount(Account.id(1000002)).orElseThrow();

    assertEquals(first, repeated);
    assertNotEquals(first, second);
    assertTrue(first.length() <= 64);
    assertTrue(first.matches("[A-Za-z0-9_-]+"));
    assertFalse(first.contains("1000001"));
  }

  @Test
  void siteModeFailsClosedWithoutASeparateSafetySecret() {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.getSafetyIdentifierKey()).thenReturn(Optional.empty());

    assertThrows(
        IllegalStateException.class,
        () -> new SafetyIdentifier(store, PluginSettings.siteDefaults()));
  }

  @Test
  void perUserModeRemainsBackwardCompatibleWhenNoSafetySecretExists() {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    SafetyIdentifier identifiers = new SafetyIdentifier(store, PluginSettings.perUserDefaults());

    assertTrue(identifiers.forAccount(Account.id(1000001)).isEmpty());
    verifyNoInteractions(store);
  }
}
