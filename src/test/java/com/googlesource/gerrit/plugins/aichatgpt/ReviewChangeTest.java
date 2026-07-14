// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.PatchSet;
import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.notedb.ChangeNotes;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackend;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class ReviewChangeTest {
  private static final Account.Id ACCOUNT_ID = Account.id(1000001);
  private static final String REVISION = "0123456789abcdef0123456789abcdef01234567";
  private static final String NEW_REVISION = "fedcba9876543210fedcba9876543210fedcba98";
  private static final Project.NameKey PROJECT = Project.nameKey("example/project");
  private static final Change.Id CHANGE_ID = Change.id(42);

  private AiAccess access;
  private ReviewAssistantService service;
  private ChangePromptBuilder promptBuilder;
  private ChangeNotes.Factory notesFactory;
  private PermissionBackend permissionBackend;
  private PermissionBackend.WithUser permissionUser;
  private PermissionBackend.ForChange freshPermissions;
  private CurrentUser currentUser;
  private ChangeResource resource;
  private ReviewChange view;

  @BeforeEach
  void setUp() {
    access = Mockito.mock(AiAccess.class);
    service = Mockito.mock(ReviewAssistantService.class);
    promptBuilder = Mockito.mock(ChangePromptBuilder.class);
    notesFactory = Mockito.mock(ChangeNotes.Factory.class);
    permissionBackend = Mockito.mock(PermissionBackend.class);
    permissionUser = Mockito.mock(PermissionBackend.WithUser.class);
    freshPermissions = Mockito.mock(PermissionBackend.ForChange.class);
    currentUser = Mockito.mock(CurrentUser.class);
    resource = Mockito.mock(ChangeResource.class);
    view = new ReviewChange(access, service, promptBuilder, notesFactory, permissionBackend);
  }

  @Test
  void accessCheckRunsBeforeService() throws Exception {
    when(access.check(resource)).thenThrow(new AuthException("denied"));

    assertThrows(AuthException.class, () -> view.apply(resource, validInput()));

    verifyNoInteractions(resource, promptBuilder, service, notesFactory);
  }

  @Test
  void rejectsMissingInputAsBadRequest() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);

    assertThrows(BadRequestException.class, () -> view.apply(resource, null));
  }

  @Test
  void returnsReviewTextWithoutAnError() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    invokePromptSupplierThenReturn("review text");

    Response<ReviewChange.Output> response = view.apply(resource, validInput());

    assertEquals(200, response.statusCode());
    assertEquals("review text", response.value().text);
    assertNull(response.value().error);
    verify(promptBuilder).build(eq(resource), eq(7), eq(REVISION), eq("question"), any());
  }

  @Test
  void returnsSafeStructuredUpstreamError() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    when(service.review(eq(ACCOUNT_ID), eq("gpt-5.6"), any(), any()))
        .thenAnswer(
            invocation -> {
              buildPrompt(invocation);
              throw new OpenAiException(429, "[rate_limit] Slow down");
            });

    Response<ReviewChange.Output> response = view.apply(resource, validInput());

    assertNull(response.value().text);
    assertEquals(429, response.value().error.statusCode);
    assertEquals("[rate_limit] Slow down", response.value().error.message);
  }

  @Test
  void rejectsStaleRevisionBeforeAdmissionOrContextConstruction() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    ReviewChange.Input input = validInput();
    input.revision = NEW_REVISION;

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, input));

    assertEquals("Revision is no longer current", error.getMessage());
    verify(notesFactory).createChecked(PROJECT, CHANGE_ID);
    verifyNoInteractions(promptBuilder, service);
  }

  @Test
  void rechecksRevisionAfterContextAndBeforeTheOutboundCall() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSetSequence(7, REVISION, 8, NEW_REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    invokePromptSupplierThenReturn("must not be returned");

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("Revision is no longer current", error.getMessage());
    verify(notesFactory, times(2)).createChecked(PROJECT, CHANGE_ID);
  }

  @Test
  void rejectsFreshPrivateStateBeforeAdmissionOrContextConstruction() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION, true);

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("AI review is disabled for private changes", error.getMessage());
    verifyNoInteractions(promptBuilder, service);
  }

  @Test
  void rechecksPrivateStateAfterContextAndBeforeTheOutboundCall() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSetSequence(7, REVISION, false, 7, REVISION, true);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    invokePromptSupplierThenReturn("must not be returned");

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("AI review is disabled for private changes", error.getMessage());
    verify(notesFactory, times(2)).createChecked(PROJECT, CHANGE_ID);
  }

  @Test
  void rechecksReadAndAiReviewPermissionsBeforeTheOutboundCall() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    invokePromptSupplierThenReturn("must not be returned");
    doNothing()
        .doThrow(new AuthException("AI review revoked"))
        .when(freshPermissions)
        .check(ChangePermission.AI_REVIEW);

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("AI review authorization changed", error.getMessage());
    verify(freshPermissions, times(2)).check(ChangePermission.READ);
    verify(freshPermissions, times(2)).check(ChangePermission.AI_REVIEW);
  }

  @Test
  void rechecksSiteCredentialEntitlementBeforeTheOutboundCall() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    invokePromptSupplierThenReturn("must not be returned");
    doNothing()
        .doThrow(new AuthException("site entitlement revoked"))
        .when(access)
        .checkSiteCredential(currentUser, PROJECT);

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("AI review authorization changed", error.getMessage());
    verify(access, times(2)).checkSiteCredential(currentUser, PROJECT);
  }

  @Test
  void discardsAReviewWhenThePatchSetChangesDuringTheOpenAiCall() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubThreePatchSetStates(7, REVISION, 7, REVISION, 8, NEW_REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenReturn("server-built prompt");
    invokePromptSupplierThenReturn("review for the old patch set");

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("Revision is no longer current", error.getMessage());
    verify(notesFactory, times(3)).createChecked(PROJECT, CHANGE_ID);
  }

  @Test
  void returnsTooManyRequestsBeforeBuildingContextWhenCapacityIsBusy() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(service.review(eq(ACCOUNT_ID), eq("gpt-5.6"), any(), any()))
        .thenThrow(new OpenAiBusyException());

    Response<ReviewChange.Output> response = view.apply(resource, validInput());

    assertEquals(429, response.statusCode());
    assertNull(response.value().text);
    assertEquals(429, response.value().error.statusCode);
    assertEquals("AI review capacity is busy; try again shortly", response.value().error.message);
    verifyNoInteractions(promptBuilder);
  }

  @Test
  void returnsSpecificSafeQuotaMessage() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(service.review(eq(ACCOUNT_ID), eq("gpt-5.6"), any(), any()))
        .thenThrow(
            new OpenAiBusyException("Site OpenAI review quota is exhausted; try again later"));

    Response<ReviewChange.Output> response = view.apply(resource, validInput());

    assertEquals(429, response.statusCode());
    assertEquals(
        "Site OpenAI review quota is exhausted; try again later", response.value().error.message);
  }

  @Test
  void rejectsOversizedQuestionBeforeReadingChangeContext() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    ReviewChange.Input input = validInput();
    input.question = "x".repeat(ChangePromptBuilder.MAX_QUESTION_CHARACTERS + 1);

    BadRequestException error =
        assertThrows(BadRequestException.class, () -> view.apply(resource, input));

    assertTrue(error.getMessage().contains("character limit"));
    verifyNoInteractions(resource, promptBuilder, service, notesFactory);
  }

  @Test
  void convertsContextFailureToSafeConflict() throws Exception {
    when(access.check(resource)).thenReturn(ACCOUNT_ID);
    stubCurrentPatchSet(7, REVISION);
    when(promptBuilder.build(eq(resource), eq(7), eq(REVISION), eq("question"), any()))
        .thenThrow(new ChangePromptBuildException("secret repository contents"));
    invokePromptSupplierThenReturn("must not be returned");

    ResourceConflictException error =
        assertThrows(ResourceConflictException.class, () -> view.apply(resource, validInput()));

    assertEquals("Review context is temporarily unavailable", error.getMessage());
  }

  private void invokePromptSupplierThenReturn(String text) throws Exception {
    when(service.review(eq(ACCOUNT_ID), eq("gpt-5.6"), any(), any()))
        .thenAnswer(
            invocation -> {
              buildPrompt(invocation);
              return text;
            });
  }

  private static String buildPrompt(org.mockito.invocation.InvocationOnMock invocation)
      throws OpenAiException {
    ReviewDeadline deadline = invocation.getArgument(2);
    ReviewAssistantService.PromptSupplier supplier = invocation.getArgument(3);
    return supplier.build(deadline);
  }

  private ReviewChange.Input validInput() {
    ReviewChange.Input input = new ReviewChange.Input();
    input.model = "gpt-5.6";
    input.question = "question";
    input.revision = REVISION;
    return input;
  }

  private void stubCurrentPatchSet(int number, String revision) {
    stubCurrentPatchSet(number, revision, false);
  }

  private void stubCurrentPatchSet(int number, String revision, boolean isPrivate) {
    ChangeNotes notes = Mockito.mock(ChangeNotes.class);
    PatchSet current = patchSet(number, revision);
    Change change = Mockito.mock(Change.class);
    when(resource.getProject()).thenReturn(PROJECT);
    when(resource.getId()).thenReturn(CHANGE_ID);
    when(notesFactory.createChecked(PROJECT, CHANGE_ID)).thenReturn(notes);
    when(notes.getCurrentPatchSet()).thenReturn(current);
    when(notes.getChange()).thenReturn(change);
    when(change.isPrivate()).thenReturn(isPrivate);
    stubFreshPermissions(notes);
  }

  private void stubCurrentPatchSetSequence(
      int firstNumber, String firstRevision, int secondNumber, String secondRevision) {
    stubCurrentPatchSetSequence(
        firstNumber, firstRevision, false, secondNumber, secondRevision, false);
  }

  private void stubCurrentPatchSetSequence(
      int firstNumber,
      String firstRevision,
      boolean firstPrivate,
      int secondNumber,
      String secondRevision,
      boolean secondPrivate) {
    ChangeNotes firstNotes = Mockito.mock(ChangeNotes.class);
    ChangeNotes secondNotes = Mockito.mock(ChangeNotes.class);
    PatchSet first = patchSet(firstNumber, firstRevision);
    PatchSet second = patchSet(secondNumber, secondRevision);
    Change firstChange = Mockito.mock(Change.class);
    Change secondChange = Mockito.mock(Change.class);
    when(resource.getProject()).thenReturn(PROJECT);
    when(resource.getId()).thenReturn(CHANGE_ID);
    when(notesFactory.createChecked(PROJECT, CHANGE_ID)).thenReturn(firstNotes, secondNotes);
    when(firstNotes.getCurrentPatchSet()).thenReturn(first);
    when(secondNotes.getCurrentPatchSet()).thenReturn(second);
    when(firstNotes.getChange()).thenReturn(firstChange);
    when(secondNotes.getChange()).thenReturn(secondChange);
    when(firstChange.isPrivate()).thenReturn(firstPrivate);
    when(secondChange.isPrivate()).thenReturn(secondPrivate);
    stubFreshPermissions(firstNotes, secondNotes);
  }

  private void stubThreePatchSetStates(
      int firstNumber,
      String firstRevision,
      int secondNumber,
      String secondRevision,
      int thirdNumber,
      String thirdRevision) {
    ChangeNotes firstNotes = notes(firstNumber, firstRevision, false);
    ChangeNotes secondNotes = notes(secondNumber, secondRevision, false);
    ChangeNotes thirdNotes = notes(thirdNumber, thirdRevision, false);
    when(resource.getProject()).thenReturn(PROJECT);
    when(resource.getId()).thenReturn(CHANGE_ID);
    when(notesFactory.createChecked(PROJECT, CHANGE_ID))
        .thenReturn(firstNotes, secondNotes, thirdNotes);
    stubFreshPermissions(firstNotes, secondNotes, thirdNotes);
  }

  private void stubFreshPermissions(ChangeNotes... notes) {
    when(resource.getUser()).thenReturn(currentUser);
    when(permissionBackend.user(currentUser)).thenReturn(permissionUser);
    for (ChangeNotes note : notes) {
      when(permissionUser.change(note)).thenReturn(freshPermissions);
    }
  }

  private static ChangeNotes notes(int number, String revision, boolean isPrivate) {
    ChangeNotes notes = Mockito.mock(ChangeNotes.class);
    Change change = Mockito.mock(Change.class);
    PatchSet current = patchSet(number, revision);
    when(notes.getCurrentPatchSet()).thenReturn(current);
    when(notes.getChange()).thenReturn(change);
    when(change.isPrivate()).thenReturn(isPrivate);
    return notes;
  }

  private static PatchSet patchSet(int number, String revision) {
    PatchSet patchSet = Mockito.mock(PatchSet.class);
    when(patchSet.number()).thenReturn(number);
    when(patchSet.commitId()).thenReturn(ObjectId.fromString(revision));
    return patchSet;
  }
}
