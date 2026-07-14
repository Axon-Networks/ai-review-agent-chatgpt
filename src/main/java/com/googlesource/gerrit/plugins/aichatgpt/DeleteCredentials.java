// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.common.Input;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestModifyView;
import com.google.gerrit.server.account.AccountResource;
import com.google.inject.Inject;
import com.google.inject.Singleton;

@Singleton
public class DeleteCredentials implements RestModifyView<AccountResource, Input> {
  private final SelfAccountAccess access;
  private final ApiKeyStore keyStore;

  @Inject
  public DeleteCredentials(SelfAccountAccess access, ApiKeyStore keyStore) {
    this.access = access;
    this.keyStore = keyStore;
  }

  @Override
  public Response<?> apply(AccountResource resource, Input ignored) throws AuthException {
    Account.Id accountId = access.check(resource);
    keyStore.delete(accountId);
    return Response.none();
  }
}
