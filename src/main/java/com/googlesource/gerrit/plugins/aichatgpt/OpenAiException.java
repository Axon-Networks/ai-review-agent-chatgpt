// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import java.time.Duration;
import java.util.Optional;

/** A safe, user-facing representation of an upstream OpenAI failure. */
public class OpenAiException extends Exception {
  private static final long serialVersionUID = 1L;
  private static final int HTTP_UNAUTHORIZED = 401;
  private static final int HTTP_FORBIDDEN = 403;
  private static final int HTTP_TOO_MANY_REQUESTS = 429;
  private static final int HTTP_SERVER_ERROR_MINIMUM = 500;

  private final int statusCode;
  private final FailureKind failureKind;
  private final Duration retryAfter;

  enum FailureKind {
    REQUEST,
    CREDENTIAL,
    RATE_LIMIT,
    TRANSIENT,
    LOCAL
  }

  OpenAiException(int statusCode, String message) {
    this(statusCode, message, null, inferFailureKind(statusCode), null);
  }

  OpenAiException(int statusCode, String message, Throwable cause) {
    this(statusCode, message, cause, inferFailureKind(statusCode), null);
  }

  OpenAiException(int statusCode, String message, Duration retryAfter) {
    this(statusCode, message, null, inferFailureKind(statusCode), retryAfter);
  }

  OpenAiException(int statusCode, String message, FailureKind failureKind, Duration retryAfter) {
    this(statusCode, message, null, failureKind, retryAfter);
  }

  OpenAiException(
      int statusCode,
      String message,
      Throwable cause,
      FailureKind failureKind,
      Duration retryAfter) {
    super(message, cause);
    this.statusCode = statusCode;
    this.failureKind = java.util.Objects.requireNonNull(failureKind, "failureKind");
    if (retryAfter != null && retryAfter.isNegative()) {
      throw new IllegalArgumentException("retryAfter must not be negative");
    }
    this.retryAfter = retryAfter;
  }

  public int statusCode() {
    return statusCode;
  }

  FailureKind failureKind() {
    return failureKind;
  }

  Optional<Duration> retryAfter() {
    return Optional.ofNullable(retryAfter);
  }

  boolean tripsSharedCircuit() {
    return failureKind == FailureKind.CREDENTIAL
        || failureKind == FailureKind.RATE_LIMIT
        || failureKind == FailureKind.TRANSIENT;
  }

  private static FailureKind inferFailureKind(int statusCode) {
    if (statusCode == HTTP_UNAUTHORIZED || statusCode == HTTP_FORBIDDEN) {
      return FailureKind.CREDENTIAL;
    }
    if (statusCode == HTTP_TOO_MANY_REQUESTS) {
      return FailureKind.RATE_LIMIT;
    }
    return statusCode >= HTTP_SERVER_ERROR_MINIMUM ? FailureKind.TRANSIENT : FailureKind.REQUEST;
  }
}
