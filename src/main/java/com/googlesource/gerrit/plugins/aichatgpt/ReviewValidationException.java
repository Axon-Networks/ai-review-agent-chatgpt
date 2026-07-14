// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

class ReviewValidationException extends Exception {
  private static final long serialVersionUID = 1L;

  ReviewValidationException(String message) {
    super(message);
  }
}
