// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.BadRequestException;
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
  private PutCredentials view;

  @BeforeEach
  void setUp() {
    access = Mockito.mock(SelfAccountAccess.class);
    keyStore = Mockito.mock(ApiKeyStore.class);
    resource = Mockito.mock(AccountResource.class);
    view = new PutCredentials(access, keyStore);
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
}
