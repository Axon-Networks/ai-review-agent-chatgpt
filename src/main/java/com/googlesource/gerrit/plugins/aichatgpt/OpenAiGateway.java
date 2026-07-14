// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import java.time.Duration;
import java.util.List;

interface OpenAiGateway {
  Duration DEFAULT_OPERATION_BUDGET = Duration.ofSeconds(60);

  default List<String> listModels(String apiKey) throws OpenAiException {
    return listModels(apiKey, DEFAULT_OPERATION_BUDGET);
  }

  List<String> listModels(String apiKey, Duration operationBudget) throws OpenAiException;

  default String review(String apiKey, String model, String prompt) throws OpenAiException {
    return review(apiKey, model, prompt, DEFAULT_OPERATION_BUDGET);
  }

  String review(String apiKey, String model, String prompt, Duration operationBudget)
      throws OpenAiException;
}
