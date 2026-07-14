// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.account.AccountResource;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class GetModelsTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  private SelfAccountAccess access;
  private ReviewAssistantService service;
  private AccountResource resource;
  private GetModels view;
  private SiteCredentialAccess siteAccess;
  private IdentifiedUser user;

  @BeforeEach
  void setUp() throws Exception {
    access = Mockito.mock(SelfAccountAccess.class);
    service = Mockito.mock(ReviewAssistantService.class);
    resource = Mockito.mock(AccountResource.class);
    siteAccess = Mockito.mock(SiteCredentialAccess.class);
    user = Mockito.mock(IdentifiedUser.class);
    when(resource.getUser()).thenReturn(user);
    view = new GetModels(access, service, siteAccess);
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    when(service.maxPromptCharacters()).thenReturn(ChangePromptBuilder.MAX_PROMPT_CHARACTERS);
  }

  @Test
  void returnsUnconfiguredStateWithoutAnError() throws Exception {
    when(service.models(ACCOUNT_ID))
        .thenReturn(new ReviewAssistantService.Models(false, List.of()));

    Response<GetModels.Output> response = view.apply(resource);

    assertEquals(200, response.statusCode());
    assertFalse(response.value().configured);
    assertTrue(response.value().models.isEmpty());
    assertEquals("", response.value().defaultModel);
    assertEquals(ChangePromptBuilder.MAX_PROMPT_CHARACTERS, response.value().maxPromptCharacters);
    assertNull(response.value().error);
  }

  @Test
  void choosesPreferredDefaultFromDiscoveredModels() throws Exception {
    when(service.models(ACCOUNT_ID))
        .thenReturn(
            new ReviewAssistantService.Models(true, List.of("gpt-4.1", "gpt-5.6", "gpt-5.6-mini")));

    Response<GetModels.Output> response = view.apply(resource);

    assertEquals(200, response.statusCode());
    assertTrue(response.value().configured);
    assertEquals("gpt-5.6", response.value().defaultModel);
    assertNull(response.value().error);
  }

  @Test
  void returnsActualHttp429WithFixedSafeErrorWhenCapacityIsBusy() throws Exception {
    when(service.models(ACCOUNT_ID)).thenThrow(new OpenAiBusyException());

    Response<GetModels.Output> response = view.apply(resource);

    assertEquals(429, response.statusCode());
    assertTrue(response.value().configured);
    assertTrue(response.value().models.isEmpty());
    assertEquals("", response.value().defaultModel);
    assertEquals(429, response.value().error.statusCode);
    assertEquals(GetModels.BUSY_MESSAGE, response.value().error.message);
  }

  @Test
  void preservesStructuredUpstreamFailureResponse() throws Exception {
    when(service.models(ACCOUNT_ID))
        .thenThrow(new OpenAiException(503, "OpenAI request was interrupted"));

    Response<GetModels.Output> response = view.apply(resource);

    assertEquals(200, response.statusCode());
    assertEquals(503, response.value().error.statusCode);
    assertEquals("OpenAI request was interrupted", response.value().error.message);
  }

  @Test
  void checksSiteEntitlementBeforeModelDiscovery() throws Exception {
    Mockito.doThrow(new AuthException("not entitled")).when(siteAccess).check(user);

    assertThrows(AuthException.class, () -> view.apply(resource));

    verify(service, never()).models(ACCOUNT_ID);
  }
}
