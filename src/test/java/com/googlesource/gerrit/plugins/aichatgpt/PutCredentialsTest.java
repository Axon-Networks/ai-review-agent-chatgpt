// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.server.account.AccountResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class PutCredentialsTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  private SelfAccountAccess access;
  private ApiKeyStore keyStore;
  private AccountResource resource;
  private OpenAiCredentialProvider credentials;
  private PutCredentials view;

  @BeforeEach
  void setUp() {
    access = Mockito.mock(SelfAccountAccess.class);
    keyStore = Mockito.mock(ApiKeyStore.class);
    credentials = Mockito.mock(OpenAiCredentialProvider.class);
    resource = Mockito.mock(AccountResource.class);
    when(credentials.userCredentialsAllowed()).thenReturn(true);
    view = new PutCredentials(access, keyStore, credentials);
  }

  @Test
  void translatesUnsafeKeyValidationIntoBadRequest() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    PutCredentials.Input input = new PutCredentials.Input();
    input.apiKey = "sk-value\r\nInjected: value";
    Mockito.doThrow(new IllegalArgumentException("API key contains unsupported characters"))
        .when(keyStore)
        .put(ACCOUNT_ID, input.apiKey);

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> view.apply(resource, input));

    assertEquals("Invalid API key format", error.getMessage());
  }

  @Test
  void storesAValidKeyWithoutReturningIt() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    PutCredentials.Input input = new PutCredentials.Input();
    input.apiKey = "sk-valid-value";

    Response<CredentialInfo> response = view.apply(resource, input);

    assertEquals(200, response.statusCode());
    assertEquals(true, response.value().configured);
    verify(keyStore).put(ACCOUNT_ID, "sk-valid-value");
  }

  @Test
  void siteModeRejectsPersonalCredentialMutationBeforeWritingSecureStore() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    when(credentials.userCredentialsAllowed()).thenReturn(false);
    PutCredentials.Input input = new PutCredentials.Input();
    input.apiKey = "sk-user-must-not-be-stored";

    assertThrows(ResourceConflictException.class, () -> view.apply(resource, input));

    Mockito.verifyNoInteractions(keyStore);
  }
}
