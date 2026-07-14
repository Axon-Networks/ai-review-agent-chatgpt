// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.server.change.ChangeResource;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class GetChangeModelsTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  @Test
  void appliesChangeAuthorizationBeforeLoadingModels() throws Exception {
    AiAccess access = Mockito.mock(AiAccess.class);
    GetModels models = Mockito.mock(GetModels.class);
    ChangeResource resource = Mockito.mock(ChangeResource.class);
    Response<GetModels.Output> expected = Response.ok(Mockito.mock(GetModels.Output.class));
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    when(models.forAccount(ACCOUNT_ID)).thenReturn(expected);

    Response<GetModels.Output> actual = new GetChangeModels(access, models).apply(resource);

    assertSame(expected, actual);
    verify(models).forAccount(ACCOUNT_ID);
  }

  @Test
  void authorizationFailureDoesNotReadCredentialsOrCallOpenAi() throws Exception {
    AiAccess access = Mockito.mock(AiAccess.class);
    GetModels models = Mockito.mock(GetModels.class);
    ChangeResource resource = Mockito.mock(ChangeResource.class);
    when(access.check(resource)).thenThrow(new AuthException("not eligible"));

    assertThrows(AuthException.class, () -> new GetChangeModels(access, models).apply(resource));

    verify(models, never()).forAccount(ACCOUNT_ID);
  }
}
