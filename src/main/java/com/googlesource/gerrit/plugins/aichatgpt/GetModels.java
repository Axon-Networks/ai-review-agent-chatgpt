// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.common.flogger.FluentLogger;
import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestReadView;
import com.google.gerrit.server.account.AccountResource;
import com.google.gerrit.server.permissions.PermissionBackendException;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Singleton
public class GetModels implements RestReadView<AccountResource> {
  private static final FluentLogger logger = FluentLogger.forEnclosingClass();
  static final String BUSY_MESSAGE = "AI review capacity is busy; try again shortly";

  public static class ErrorInfo {
    public final int statusCode;
    public final String message;

    ErrorInfo(int statusCode, String message) {
      this.statusCode = statusCode;
      this.message = message;
    }
  }

  public static class Output {
    public final boolean configured;
    public final List<String> models;
    public final String defaultModel;
    public final int maxPromptCharacters;
    public final ErrorInfo error;

    Output(
        boolean configured,
        List<String> models,
        String defaultModel,
        int maxPromptCharacters,
        ErrorInfo error) {
      this.configured = configured;
      this.models = models;
      this.defaultModel = defaultModel;
      this.maxPromptCharacters = maxPromptCharacters;
      this.error = error;
    }
  }

  private final SelfAccountAccess access;
  private final ReviewAssistantService service;
  private final SiteCredentialAccess siteAccess;

  @Inject
  public GetModels(
      SelfAccountAccess access, ReviewAssistantService service, SiteCredentialAccess siteAccess) {
    this.access = access;
    this.service = service;
    this.siteAccess = siteAccess;
  }

  @Override
  public Response<Output> apply(AccountResource resource)
      throws AuthException, PermissionBackendException {
    Account.Id accountId = access.check(resource);
    siteAccess.check(resource.getUser());
    return forAccount(accountId);
  }

  Response<Output> forAccount(Account.Id accountId) {
    try {
      ReviewAssistantService.Models result = service.models(accountId);
      String defaultModel = chooseDefaultModel(result.models());
      return Response.withMustRevalidate(
          new Output(
              result.configured(),
              result.models(),
              defaultModel,
              service.maxPromptCharacters(),
              null));
    } catch (OpenAiBusyException e) {
      return Response.withStatusCode(
          429,
          new Output(
              true,
              List.of(),
              "",
              service.maxPromptCharacters(),
              new ErrorInfo(429, e.getMessage())));
    } catch (OpenAiException e) {
      logger.atWarning().atMostEvery(1, TimeUnit.MINUTES).log(
          "OpenAI model discovery failed with status %d", e.statusCode());
      return Response.withMustRevalidate(
          new Output(
              true,
              List.of(),
              "",
              service.maxPromptCharacters(),
              new ErrorInfo(e.statusCode(), e.getMessage())));
    }
  }

  private static String chooseDefaultModel(List<String> models) {
    if (models.contains("gpt-5.6")) {
      return "gpt-5.6";
    }
    return models.isEmpty() ? "" : models.getFirst();
  }
}
