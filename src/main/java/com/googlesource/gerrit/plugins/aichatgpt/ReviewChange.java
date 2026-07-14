// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import com.google.common.flogger.FluentLogger;
import com.google.gerrit.entities.Account;
import com.google.gerrit.entities.PatchSet;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestModifyView;
import com.google.gerrit.server.change.ChangeResource;
import com.google.gerrit.server.notedb.ChangeNotes;
import com.google.gerrit.server.permissions.ChangePermission;
import com.google.gerrit.server.permissions.PermissionBackend;
import com.google.gerrit.server.permissions.PermissionBackendException;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.lib.ObjectId;

@Singleton
public class ReviewChange implements RestModifyView<ChangeResource, ReviewChange.Input> {
  private static final FluentLogger logger = FluentLogger.forEnclosingClass();
  static final Duration BACKEND_OPERATION_TIMEOUT = Duration.ofSeconds(105);

  private record CurrentPatchSet(int number, String revision) {}

  public static class Input {
    public String model;
    public String question;
    public String revision;
  }

  public static class ErrorInfo {
    public final int statusCode;
    public final String message;

    ErrorInfo(int statusCode, String message) {
      this.statusCode = statusCode;
      this.message = message;
    }
  }

  public static class Output {
    public final String text;
    public final ErrorInfo error;

    private Output(String text, ErrorInfo error) {
      this.text = text;
      this.error = error;
    }

    static Output success(String text) {
      return new Output(text, null);
    }

    static Output error(OpenAiException error) {
      return new Output(null, new ErrorInfo(error.statusCode(), error.getMessage()));
    }

    static Output busy() {
      return new Output(
          null,
          new ErrorInfo(429, "AI review capacity is busy; try again shortly"));
    }
  }

  private final AiAccess access;
  private final ReviewAssistantService service;
  private final ChangePromptBuilder promptBuilder;
  private final ChangeNotes.Factory notesFactory;
  private final PermissionBackend permissionBackend;

  @Inject
  public ReviewChange(
      AiAccess access,
      ReviewAssistantService service,
      ChangePromptBuilder promptBuilder,
      ChangeNotes.Factory notesFactory,
      PermissionBackend permissionBackend) {
    this.access = access;
    this.service = service;
    this.promptBuilder = promptBuilder;
    this.notesFactory = notesFactory;
    this.permissionBackend = permissionBackend;
  }

  @Override
  public Response<Output> apply(ChangeResource resource, Input input) throws Exception {
    ReviewDeadline deadline = ReviewDeadline.start(BACKEND_OPERATION_TIMEOUT);
    Account.Id accountId = access.check(resource);
    if (input == null) {
      throw new BadRequestException("Request body must be provided");
    }
    validateInput(input);

    CurrentPatchSet current = currentPatchSet(resource);
    if (!input.revision.equals(current.revision())) {
      throw new ResourceConflictException("Revision is no longer current");
    }

    try {
      String reviewText =
          service.review(
              accountId,
              input.model,
              deadline,
              operationDeadline -> {
                    String prompt;
                    try {
                      prompt =
                          promptBuilder.build(
                              resource,
                              current.number(),
                              current.revision(),
                              input.question,
                              operationDeadline);
                    } catch (ChangePromptBuildException e) {
                      logger.atWarning().atMostEvery(1, TimeUnit.MINUTES).log(
                          "AI review context construction failed");
                      throw new ReviewContextException(
                          "Review context is temporarily unavailable", e);
                    }

                    CurrentPatchSet latest;
                    try {
                      latest = currentPatchSet(resource);
                    } catch (ResourceConflictException e) {
                      throw new ReviewContextException(e.getMessage(), e);
                    } catch (AuthException | PermissionBackendException e) {
                      throw new ReviewContextException(
                          "AI review authorization changed", e);
                    }
                    if (latest.number() != current.number()
                        || !current.revision().equals(latest.revision())) {
                      throw new ReviewContextException("Revision is no longer current");
                    }
                    operationDeadline.remainingOrThrow();
                    return prompt;
                  });

      deadline.remainingOrThrow();
      CurrentPatchSet afterReview = currentPatchSet(resource);
      if (afterReview.number() != current.number()
          || !current.revision().equals(afterReview.revision())) {
        throw new ResourceConflictException("Revision is no longer current");
      }
      deadline.remainingOrThrow();
      return Response.withMustRevalidate(Output.success(reviewText));
    } catch (ReviewValidationException e) {
      throw new BadRequestException(e.getMessage());
    } catch (ApiKeyNotConfiguredException e) {
      throw new ResourceConflictException(e.getMessage());
    } catch (ReviewContextException e) {
      throw new ResourceConflictException(e.getMessage());
    } catch (OpenAiBusyException e) {
      return Response.withStatusCode(429, Output.busy());
    } catch (OpenAiException e) {
      logger.atWarning().atMostEvery(1, TimeUnit.MINUTES).log(
          "OpenAI review failed with status %d", e.statusCode());
      return Response.withMustRevalidate(Output.error(e));
    }
  }

  private CurrentPatchSet currentPatchSet(ChangeResource resource)
      throws ResourceConflictException, AuthException, PermissionBackendException {
    try {
      // Create fresh notes on every check so a patch set uploaded while context
      // is being built cannot be hidden by ChangeResource's request snapshot.
      ChangeNotes notes = notesFactory.createChecked(resource.getProject(), resource.getId());
      PermissionBackend.ForChange permissions =
          permissionBackend.user(resource.getUser()).change(notes);
      permissions.check(ChangePermission.READ);
      permissions.check(ChangePermission.AI_REVIEW);
      if (notes.getChange().isPrivate()) {
        throw new ResourceConflictException("AI review is disabled for private changes");
      }
      PatchSet patchSet = notes.getCurrentPatchSet();
      if (patchSet == null) {
        throw new ResourceConflictException("Unable to verify the current revision");
      }
      return new CurrentPatchSet(patchSet.number(), patchSet.commitId().name());
    } catch (ResourceConflictException | AuthException | PermissionBackendException e) {
      throw e;
    } catch (RuntimeException e) {
      throw new ResourceConflictException("Unable to verify the current revision");
    }
  }

  private static void validateInput(Input input) throws BadRequestException {
    if (input.model == null || input.model.isBlank()) {
      throw new BadRequestException("Model must be provided");
    }
    if (input.model.length() > ModelPolicy.MAX_MODEL_ID_CHARACTERS) {
      throw new BadRequestException("Model exceeds the character limit");
    }
    if (input.question == null
        || input.question.length() > ChangePromptBuilder.MAX_QUESTION_CHARACTERS) {
      throw new BadRequestException(
          "Question must be provided within the "
              + ChangePromptBuilder.MAX_QUESTION_CHARACTERS
              + " character limit");
    }
    if (input.question.isBlank()) {
      throw new BadRequestException("Question must be non-empty");
    }
    if (input.revision == null || !ObjectId.isId(input.revision)) {
      throw new BadRequestException("Revision must be a full commit SHA");
    }
  }
}
