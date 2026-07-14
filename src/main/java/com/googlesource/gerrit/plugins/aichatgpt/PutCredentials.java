// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestModifyView;
import com.google.gerrit.server.account.AccountResource;
import com.google.inject.Inject;
import com.google.inject.Singleton;

@Singleton
public class PutCredentials implements RestModifyView<AccountResource, PutCredentials.Input> {
  public static class Input {
    public String apiKey;
  }

  private final SelfAccountAccess access;
  private final ApiKeyStore keyStore;
  private final OpenAiCredentialProvider credentials;

  @Inject
  public PutCredentials(
      SelfAccountAccess access, ApiKeyStore keyStore, OpenAiCredentialProvider credentials) {
    this.access = access;
    this.keyStore = keyStore;
    this.credentials = credentials;
  }

  @Override
  public Response<CredentialInfo> apply(AccountResource resource, Input input)
      throws AuthException, BadRequestException, ResourceConflictException {
    Account.Id accountId = access.check(resource);
    if (!credentials.userCredentialsAllowed()) {
      throw new ResourceConflictException(
          "OpenAI credentials are managed by the Gerrit administrator");
    }
    if (input == null || input.apiKey == null || input.apiKey.isBlank()) {
      throw new BadRequestException("apiKey must be present and non-empty");
    }
    try {
      keyStore.put(accountId, input.apiKey);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException("Invalid API key format");
    }
    return Response.withMustRevalidate(new CredentialInfo(true));
  }
}
