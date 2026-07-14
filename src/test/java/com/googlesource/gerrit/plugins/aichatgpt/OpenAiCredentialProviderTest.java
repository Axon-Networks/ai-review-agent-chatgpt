// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class OpenAiCredentialProviderTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  @Test
  void perUserModeUsesOnlyTheUsersCredential() {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-user"));
    OpenAiCredentialProvider provider =
        new OpenAiCredentialProvider(store, PluginSettings.perUserDefaults());

    OpenAiCredentialProvider.Credential credential = provider.get(ACCOUNT_ID).orElseThrow();

    assertEquals("sk-user", credential.apiKey());
    assertEquals(OpenAiCredentialProvider.Source.PER_USER, credential.source());
    assertFalse(credential.shared());
    verify(store).get(ACCOUNT_ID);
    verifyNoMoreInteractions(store);
  }

  @Test
  void siteModeUsesOnlyTheSiteCredentialWithoutPersonalFallback() {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.getSite()).thenReturn(Optional.empty());
    when(store.get(ACCOUNT_ID)).thenReturn(Optional.of("sk-user-must-not-be-used"));
    OpenAiCredentialProvider provider =
        new OpenAiCredentialProvider(store, PluginSettings.siteDefaults());

    assertTrue(provider.get(ACCOUNT_ID).isEmpty());
    assertTrue(provider.userCredentialsAllowed() == false);
    verify(store).getSite();
    verifyNoMoreInteractions(store);
  }

  @Test
  void siteModeSharesOneCredentialCacheIdentityAcrossAccounts() {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    when(store.getSite()).thenReturn(Optional.of("sk-site"));
    OpenAiCredentialProvider provider =
        new OpenAiCredentialProvider(store, PluginSettings.siteDefaults());

    OpenAiCredentialProvider.Credential first = provider.get(ACCOUNT_ID).orElseThrow();
    OpenAiCredentialProvider.Credential second = provider.get(Account.id(1000002)).orElseThrow();

    assertEquals(OpenAiCredentialProvider.Source.SITE, first.source());
    assertTrue(first.shared());
    assertEquals(first.cacheIdentity(), second.cacheIdentity());
  }
}
