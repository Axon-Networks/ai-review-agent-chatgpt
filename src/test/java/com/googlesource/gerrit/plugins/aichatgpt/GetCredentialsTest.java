// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.account.AccountResource;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class GetCredentialsTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  private SelfAccountAccess selfAccess;
  private OpenAiCredentialProvider credentials;
  private SiteCredentialAccess siteAccess;
  private AccountResource resource;
  private IdentifiedUser user;

  @BeforeEach
  void setUp() throws Exception {
    selfAccess = Mockito.mock(SelfAccountAccess.class);
    credentials = Mockito.mock(OpenAiCredentialProvider.class);
    siteAccess = Mockito.mock(SiteCredentialAccess.class);
    resource = Mockito.mock(AccountResource.class);
    user = Mockito.mock(IdentifiedUser.class);
    when(selfAccess.check(resource)).thenReturn(ACCOUNT_ID);
    when(resource.getUser()).thenReturn(user);
  }

  @Test
  void reportsBackwardCompatiblePerUserStatusWithoutReturningTheKey() throws Exception {
    when(credentials.mode()).thenReturn(PluginSettings.CredentialMode.PER_USER);
    when(credentials.userCredentialsAllowed()).thenReturn(true);
    when(siteAccess.isAllowed(user)).thenReturn(true);
    OpenAiCredentialProvider.Credential configuredCredential =
        credential("sk-secret", OpenAiCredentialProvider.Source.PER_USER, ACCOUNT_ID);
    when(credentials.get(ACCOUNT_ID)).thenReturn(Optional.of(configuredCredential));

    Response<CredentialInfo> response =
        new GetCredentials(selfAccess, credentials, siteAccess).apply(resource);

    CredentialInfo info = response.value();
    assertTrue(info.configured);
    assertEquals("per_user", info.credentialMode);
    assertEquals("per_user", info.credentialSource);
    assertTrue(info.userCredentialsAllowed);
    assertTrue(info.authorized);
    assertFalse(info.toString().contains("sk-secret"));
  }

  @Test
  void siteStatusChecksEntitlementBeforeReadingTheCredential() throws Exception {
    when(credentials.mode()).thenReturn(PluginSettings.CredentialMode.SITE);
    when(credentials.userCredentialsAllowed()).thenReturn(false);
    when(siteAccess.isAllowed(user)).thenReturn(false);

    CredentialInfo info =
        new GetCredentials(selfAccess, credentials, siteAccess).apply(resource).value();

    assertFalse(info.configured);
    assertEquals("site", info.credentialMode);
    assertEquals("none", info.credentialSource);
    assertFalse(info.userCredentialsAllowed);
    assertFalse(info.authorized);
    verify(credentials, never()).get(ACCOUNT_ID);
  }

  @Test
  void authorizedSiteUserSeesOnlyEffectiveConfiguredState() throws Exception {
    when(credentials.mode()).thenReturn(PluginSettings.CredentialMode.SITE);
    when(credentials.userCredentialsAllowed()).thenReturn(false);
    when(siteAccess.isAllowed(user)).thenReturn(true);
    OpenAiCredentialProvider.Credential configuredCredential =
        credential("sk-site", OpenAiCredentialProvider.Source.SITE, null);
    when(credentials.get(ACCOUNT_ID)).thenReturn(Optional.of(configuredCredential));

    CredentialInfo info =
        new GetCredentials(selfAccess, credentials, siteAccess).apply(resource).value();

    assertTrue(info.configured);
    assertEquals("site", info.credentialSource);
    assertTrue(info.authorized);
  }

  private static OpenAiCredentialProvider.Credential credential(
      String key, OpenAiCredentialProvider.Source source, Account.Id accountId) {
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    if (source == OpenAiCredentialProvider.Source.SITE) {
      when(store.getSite()).thenReturn(Optional.of(key));
      return new OpenAiCredentialProvider(store, PluginSettings.siteDefaults())
          .get(ACCOUNT_ID)
          .orElseThrow();
    }
    when(store.get(accountId)).thenReturn(Optional.of(key));
    return new OpenAiCredentialProvider(store, PluginSettings.perUserDefaults())
        .get(accountId)
        .orElseThrow();
  }
}
