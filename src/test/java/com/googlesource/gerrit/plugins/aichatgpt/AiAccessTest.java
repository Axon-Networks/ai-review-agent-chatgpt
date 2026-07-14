// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.entities.Change;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackend;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class AiAccessTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);

  private CurrentUser user;
  private Change change;
  private PermissionBackend.ForChange permissions;
  private ChangeResource resource;
  private AiAccess access;
  private SiteCredentialAccess siteCredentialAccess;

  @BeforeEach
  void setUp() {
    user = Mockito.mock(CurrentUser.class);
    change = Mockito.mock(Change.class);
    permissions = Mockito.mock(PermissionBackend.ForChange.class);
    resource = Mockito.mock(ChangeResource.class);
    siteCredentialAccess = Mockito.mock(SiteCredentialAccess.class);
    access = new AiAccess(siteCredentialAccess);

    when(resource.getUser()).thenReturn(user);
    when(resource.getChange()).thenReturn(change);
    when(resource.permissions()).thenReturn(permissions);
  }

  @Test
  void rejectsAnonymousBeforeCheckingPermissions() throws Exception {
    when(user.isIdentifiedUser()).thenReturn(false);

    assertThrows(AuthException.class, () -> access.check(resource));
    verify(permissions, never()).check(ChangePermission.AI_REVIEW);
  }

  @Test
  void rejectsImpersonatedAiReview() {
    when(user.isIdentifiedUser()).thenReturn(true);
    when(user.isImpersonating()).thenReturn(true);

    assertThrows(AuthException.class, () -> access.check(resource));
  }

  @Test
  void rejectsPrivateChangesBeforeAnyOutboundWork() throws Exception {
    when(user.isIdentifiedUser()).thenReturn(true);
    when(user.getAccountId()).thenReturn(ACCOUNT_ID);
    when(change.isPrivate()).thenReturn(true);

    assertThrows(ResourceConflictException.class, () -> access.check(resource));
    verify(permissions).check(ChangePermission.AI_REVIEW);
  }

  @Test
  void checksAiReviewPermissionAndReturnsAccount() throws Exception {
    when(user.isIdentifiedUser()).thenReturn(true);
    when(user.getAccountId()).thenReturn(ACCOUNT_ID);
    when(change.isPrivate()).thenReturn(false);

    assertEquals(ACCOUNT_ID, access.check(resource));
    verify(permissions).check(ChangePermission.AI_REVIEW);
    verify(siteCredentialAccess).check(user);
    verify(siteCredentialAccess).checkProject(resource.getProject());
  }
}
