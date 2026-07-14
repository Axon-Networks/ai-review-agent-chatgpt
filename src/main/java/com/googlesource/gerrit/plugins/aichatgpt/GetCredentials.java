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
  private final ApiKeyStore keyStore;

  @Inject
  public GetCredentials(SelfAccountAccess access, ApiKeyStore keyStore) {
    this.access = access;
    this.keyStore = keyStore;
  }

  @Override
  public Response<CredentialInfo> apply(AccountResource resource) throws AuthException {
    Account.Id accountId = access.check(resource);
    return Response.withMustRevalidate(new CredentialInfo(keyStore.get(accountId).isPresent()));
  }
}
