// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestReadView;
import com.google.gerrit.server.account.AccountResource;
import com.google.inject.Inject;
import com.google.inject.Singleton;

@Singleton
public class GetCredentials implements RestReadView<AccountResource> {
  private final SelfAccountAccess access;
  private final OpenAiCredentialProvider credentials;
  private final SiteCredentialAccess siteAccess;

  @Inject
  public GetCredentials(
      SelfAccountAccess access,
      OpenAiCredentialProvider credentials,
      SiteCredentialAccess siteAccess) {
    this.access = access;
    this.credentials = credentials;
    this.siteAccess = siteAccess;
  }

  @Override
  public Response<CredentialInfo> apply(AccountResource resource) throws AuthException {
    Account.Id accountId = access.check(resource);
    boolean authorized = siteAccess.isAllowed(resource.getUser());
    java.util.Optional<OpenAiCredentialProvider.Credential> credential =
        authorized ? credentials.get(accountId) : java.util.Optional.empty();
    String source = credential.map(value -> value.source().wireName()).orElse("none");
    return Response.withMustRevalidate(
        new CredentialInfo(
            credential.isPresent(),
            credentials.mode().wireName(),
            source,
            credentials.userCredentialsAllowed(),
            authorized));
  }
}
