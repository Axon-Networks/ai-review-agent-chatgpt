// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.account.AccountResource;
import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.inject.Singleton;

/** Restricts credential operations to the authenticated, non-impersonated account itself. */
@Singleton
class SelfAccountAccess {
  private final Provider<CurrentUser> currentUser;

  @Inject
  SelfAccountAccess(Provider<CurrentUser> currentUser) {
    this.currentUser = currentUser;
  }

  Account.Id check(AccountResource resource) throws AuthException {
    CurrentUser caller = currentUser.get();
    if (!caller.isIdentifiedUser()) {
      throw new AuthException("Authentication required");
    }
    if (caller.isImpersonating()) {
      throw new AuthException("Impersonated access to OpenAI credentials is not allowed");
    }
    Account.Id target = resource.getUser().getAccountId();
    if (!target.equals(caller.getAccountId())) {
      throw new AuthException("Access to another account's OpenAI credentials is not allowed");
    }
    return target;
  }
}
