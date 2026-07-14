// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.account.AccountResource;
import com.google.inject.Provider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class SelfAccountAccessTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  private CurrentUser caller;
  private IdentifiedUser targetUser;
  private SelfAccountAccess access;

  @BeforeEach
  void setUp() {
    caller = Mockito.mock(CurrentUser.class);
    targetUser = Mockito.mock(IdentifiedUser.class);
    Provider<CurrentUser> currentUser = () -> caller;
    access = new SelfAccountAccess(currentUser);
    when(targetUser.getAccountId()).thenReturn(ACCOUNT_ID);
  }

  @Test
  void rejectsAnonymousUsers() {
    when(caller.isIdentifiedUser()).thenReturn(false);

    assertThrows(AuthException.class, () -> access.check(new AccountResource(targetUser)));
  }

  @Test
  void rejectsImpersonatedCredentialAccess() {
    when(caller.isIdentifiedUser()).thenReturn(true);
    when(caller.isImpersonating()).thenReturn(true);

    assertThrows(AuthException.class, () -> access.check(new AccountResource(targetUser)));
  }

  @Test
  void rejectsAccessToAnotherAccountsCredentials() {
    when(caller.isIdentifiedUser()).thenReturn(true);
    when(caller.getAccountId()).thenReturn(Account.id(1000002));

    assertThrows(AuthException.class, () -> access.check(new AccountResource(targetUser)));
  }

  @Test
  void returnsTheAuthenticatedSelfAccount() throws Exception {
    when(caller.isIdentifiedUser()).thenReturn(true);
    when(caller.getAccountId()).thenReturn(ACCOUNT_ID);

    assertEquals(ACCOUNT_ID, access.check(new AccountResource(targetUser)));
  }
}
