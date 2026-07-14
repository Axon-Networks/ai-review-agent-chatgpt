// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.common.Input;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.server.account.AccountResource;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class DeleteCredentialsTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  @Test
  void perUserModeDeletesOnlyTheUsersCredential() throws Exception {
    SelfAccountAccess access = Mockito.mock(SelfAccountAccess.class);
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    OpenAiCredentialProvider credentials = Mockito.mock(OpenAiCredentialProvider.class);
    AccountResource resource = Mockito.mock(AccountResource.class);
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    when(credentials.userCredentialsAllowed()).thenReturn(true);

    new DeleteCredentials(access, store, credentials).apply(resource, new Input());

    verify(store).delete(ACCOUNT_ID);
  }

  @Test
  void siteModeRejectsDeleteBeforeTouchingSecureStore() throws Exception {
    SelfAccountAccess access = Mockito.mock(SelfAccountAccess.class);
    ApiKeyStore store = Mockito.mock(ApiKeyStore.class);
    OpenAiCredentialProvider credentials = Mockito.mock(OpenAiCredentialProvider.class);
    AccountResource resource = Mockito.mock(AccountResource.class);
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    when(credentials.userCredentialsAllowed()).thenReturn(false);

    assertThrows(
        ResourceConflictException.class,
        () -> new DeleteCredentials(access, store, credentials).apply(resource, new Input()));

    Mockito.verifyNoInteractions(store);
  }
}
