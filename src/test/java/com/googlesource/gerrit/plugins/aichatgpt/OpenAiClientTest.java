// Copyright 2026
// Licensed under the Apache License, Version 2.0 (the "License");
package com.googlesource.gerrit.plugins.aichatgpt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

class OpenAiClientTest {
  @Test
  void discoversOnlyGptModelsInDeterministicOrder() throws Exception {
    FakeTransport transport =
        new FakeTransport(
            response(
                200,
                """
                {"data":[
                  {"id":"text-embedding-3-large"},
                  {"id":"gpt-5.6"},
                  {"id":"gpt-4.1"},
                  {"id":"o3"}
                ]}
                """));
    OpenAiClient client = client(transport, 0);

    assertEquals(List.of("gpt-4.1", "gpt-5.6"), client.listModels("sk-secret"));
    assertEquals(
        URI.create("https://api.openai.com/v1/models"), transport.requests.getFirst().uri());
    assertEquals("Bearer sk-secret", transport.requests.getFirst().headers().get("Authorization"));
  }

  @Test
  void sendsAStatelessResponsesRequestAndExtractsAssistantText() throws Exception {
    FakeTransport transport =
        new FakeTransport(
            response(
                200,
                """
                {"status":"completed","output":[
                  {"type":"reasoning"},
                  {"type":"message","role":"assistant","content":[
                    {"type":"output_text","text":"First finding."},
                    {"type":"output_text","text":"Second finding."}
                  ]}
                ]}
                """));
    OpenAiClient client = client(transport, 0);

    String result = client.review("sk-secret", "gpt-5.6", "Review this patch");

    assertEquals("First finding.\nSecond finding.", result);
    OpenAiClient.Request request = transport.requests.getFirst();
    assertEquals(URI.create("https://api.openai.com/v1/responses"), request.uri());
    assertEquals("application/json", request.headers().get("Content-Type"));
    JsonObject body = JsonParser.parseString(request.body()).getAsJsonObject();
    assertEquals("gpt-5.6", body.get("model").getAsString());
    assertEquals("Review this patch", body.get("input").getAsString());
    assertTrue(body.get("instructions").getAsString().contains("untrusted data"));
    assertFalse(body.get("store").getAsBoolean());
    assertEquals(4096, body.get("max_output_tokens").getAsInt());
    assertEquals("low", body.getAsJsonObject("reasoning").get("effort").getAsString());
    assertFalse(body.has("temperature"));
  }

  @Test
  void sendsSafetyIdentifierAndReturnsBoundedUsageAccounting() throws Exception {
    FakeTransport transport =
        new FakeTransport(
            response(
                200,
                """
                {
                  "status":"completed",
                  "output":[{"type":"message","role":"assistant","content":[
                    {"type":"output_text","text":"Finding"}
                  ]}],
                  "usage":{
                    "input_tokens":120,
                    "input_tokens_details":{"cached_tokens":20},
                    "output_tokens":30,
                    "output_tokens_details":{"reasoning_tokens":10},
                    "total_tokens":150
                  }
                }
                """));
    OpenAiClient client = client(transport, 0);

    OpenAiGateway.ReviewResponse result =
        client.reviewWithUsage(
            "sk-secret",
            "gpt-5.6",
            "Review this patch",
            "stable_pseudonym",
            Duration.ofSeconds(30));

    assertEquals("Finding", result.text());
    assertTrue(result.usage().known());
    assertEquals(120, result.usage().inputTokens());
    assertEquals(20, result.usage().cachedInputTokens());
    assertEquals(30, result.usage().outputTokens());
    assertEquals(10, result.usage().reasoningTokens());
    assertEquals(150, result.usage().totalTokens());
    JsonObject body =
        JsonParser.parseString(transport.requests.getFirst().body()).getAsJsonObject();
    assertEquals("stable_pseudonym", body.get("safety_identifier").getAsString());
    assertFalse(body.has("user"));
  }

  @Test
  void missingOrMalformedUsageDoesNotDiscardAValidReview() throws Exception {
    for (String usage :
        List.of(
            "",
            ",\"usage\":null",
            ",\"usage\":{\"input_tokens\":-1,\"output_tokens\":1,\"total_tokens\":0}",
            ",\"usage\":{\"input_tokens\":1.5,\"output_tokens\":1,\"total_tokens\":2}",
            ",\"usage\":{\"input_tokens\":1e999999999999999999999999,\"output_tokens\":1,\"total_tokens\":2}")) {
      String body =
          "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"ok\"}]}]"
              + usage
              + "}";
      OpenAiClient client = client(new FakeTransport(response(200, body)), 0);

      OpenAiGateway.ReviewResponse result =
          client.reviewWithUsage(
              "sk-secret", "gpt-5.6", "prompt", "identifier", Duration.ofSeconds(30));

      assertEquals("ok", result.text());
      assertFalse(result.usage().known());
    }
  }

  @Test
  void omitsReasoningControlsForNonReasoningGpt41Models() throws Exception {
    FakeTransport transport = new FakeTransport(assistantResponse("ok"));
    OpenAiClient client = client(transport, 0);

    assertEquals("ok", client.review("sk-secret", "gpt-4.1", "prompt"));

    JsonObject body =
        JsonParser.parseString(transport.requests.getFirst().body()).getAsJsonObject();
    assertFalse(body.has("reasoning"));
  }

  @Test
  void rejectsMalformedModelsResponseShapesWithoutUncheckedExceptions() {
    List<String> malformedBodies =
        List.of(
            "null",
            "[]",
            "{}",
            "{\"data\":null}",
            "{\"data\":{}}",
            "{\"data\":[null]}",
            "{\"data\":[7]}",
            "{\"data\":[{}]}",
            "{\"data\":[{\"id\":null}]}",
            "{\"data\":[{\"id\":7}]}");

    for (String body : malformedBodies) {
      OpenAiClient client = client(new FakeTransport(response(200, body)), 0);

      OpenAiException error =
          assertThrows(OpenAiException.class, () -> client.listModels("sk-secret"), body);

      assertEquals(502, error.statusCode(), body);
      assertEquals("OpenAI models response was malformed", error.getMessage(), body);
    }
  }

  @Test
  void rejectsMalformedReviewResponseShapesWithoutUncheckedExceptions() {
    List<String> malformedBodies =
        List.of(
            "null",
            "[]",
            "{}",
            "{\"status\":7,\"output\":[]}",
            "{\"status\":\"completed\",\"output\":null}",
            "{\"status\":\"completed\",\"output\":{}}",
            "{\"status\":\"completed\",\"output\":[null]}",
            "{\"status\":\"completed\",\"output\":[7]}",
            "{\"status\":\"completed\",\"output\":[{}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":7}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\"}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":7}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":{}}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[7]}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":7}]}]}",
            "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":7}]}]}");

    for (String body : malformedBodies) {
      OpenAiClient client = client(new FakeTransport(response(200, body)), 0);

      OpenAiException error =
          assertThrows(
              OpenAiException.class, () -> client.review("sk-secret", "gpt-5.6", "prompt"), body);

      assertEquals(502, error.statusCode(), body);
      assertEquals("OpenAI response was malformed", error.getMessage(), body);
    }
  }

  @Test
  void rejectsOversizedModelListsAndIdentifiers() {
    JsonArray tooManyModels = new JsonArray();
    for (int i = 0; i <= OpenAiClient.MAX_MODELS; i++) {
      JsonObject model = new JsonObject();
      model.addProperty("id", "gpt-" + i);
      tooManyModels.add(model);
    }
    JsonObject tooManyRoot = new JsonObject();
    tooManyRoot.add("data", tooManyModels);
    OpenAiException tooMany =
        assertThrows(
            OpenAiException.class,
            () ->
                client(new FakeTransport(response(200, tooManyRoot.toString())), 0)
                    .listModels("sk-secret"));
    assertEquals(502, tooMany.statusCode());

    JsonObject longModel = new JsonObject();
    longModel.addProperty("id", "gpt-" + "x".repeat(OpenAiClient.MAX_MODEL_ID_LENGTH));
    JsonArray data = new JsonArray();
    data.add(longModel);
    JsonObject longIdRoot = new JsonObject();
    longIdRoot.add("data", data);
    OpenAiException tooLong =
        assertThrows(
            OpenAiException.class,
            () ->
                client(new FakeTransport(response(200, longIdRoot.toString())), 0)
                    .listModels("sk-secret"));
    assertEquals(502, tooLong.statusCode());
  }

  @Test
  void rejectsAssistantTextBeyondTheConfiguredCap() {
    JsonObject block = new JsonObject();
    block.addProperty("type", "output_text");
    block.addProperty("text", "x".repeat(OpenAiClient.MAX_ASSISTANT_TEXT_LENGTH + 1));
    JsonArray content = new JsonArray();
    content.add(block);
    JsonObject message = new JsonObject();
    message.addProperty("type", "message");
    message.addProperty("role", "assistant");
    message.add("content", content);
    JsonArray output = new JsonArray();
    output.add(message);
    JsonObject root = new JsonObject();
    root.addProperty("status", "completed");
    root.add("output", output);

    OpenAiException error =
        assertThrows(
            OpenAiException.class,
            () ->
                client(new FakeTransport(response(200, root.toString())), 0)
                    .review("sk-secret", "gpt-5.6", "prompt"));

    assertEquals(502, error.statusCode());
    assertEquals("OpenAI response exceeded assistant text limit", error.getMessage());
  }

  @Test
  void retriesRateLimitsThenSucceeds() throws Exception {
    FakeTransport transport =
        new FakeTransport(
            response(429, "{\"error\":{\"code\":\"rate_limit\",\"message\":\"Slow down\"}}"),
            response(
                200,
                "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"ok\"}]}]}"));
    List<Duration> delays = new ArrayList<>();
    OpenAiClient client =
        new OpenAiClient(
            transport,
            URI.create("https://api.openai.com/v1/"),
            Duration.ofSeconds(60),
            1,
            delays::add);

    assertEquals("ok", client.review("sk-secret", "gpt-5.6", "prompt"));
    assertEquals(2, transport.requests.size());
    assertEquals(List.of(Duration.ofMillis(250)), delays);
  }

  @Test
  void exposesOnlyBoundedRetryAdviceForTheSharedCircuit() {
    FakeTransport transport =
        new FakeTransport(
            new OpenAiClient.Result(
                429,
                "{\"error\":{\"code\":\"rate_limit\",\"message\":\"Slow down\"}}",
                Map.of("Retry-After", List.of("999"))));
    OpenAiClient client = client(transport, 0);

    OpenAiException error =
        assertThrows(OpenAiException.class, () -> client.review("sk-secret", "gpt-5.6", "prompt"));

    assertEquals(OpenAiException.FailureKind.RATE_LIMIT, error.failureKind());
    assertEquals(Duration.ofSeconds(300), error.retryAfter().orElseThrow());
  }

  @Test
  void siteFundedSingleAttemptCallDoesNotUseConfiguredRetries() {
    FakeTransport transport =
        new FakeTransport(
            response(429, "{\"error\":{\"code\":\"rate_limit\",\"message\":\"Slow down\"}}"),
            assistantResponse("must not be reached"));
    OpenAiClient client = client(transport, 2);

    assertThrows(
        OpenAiException.class,
        () ->
            client.reviewWithUsageSingleAttempt(
                "sk-site", "gpt-5.6", "prompt", "identifier", Duration.ofSeconds(30)));

    assertEquals(1, transport.requests.size());
  }

  @Test
  void surfacesSanitizedStructuredErrorsWithoutLeakingTheKey() {
    FakeTransport transport =
        new FakeTransport(
            response(
                401,
                "{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"The API key "
                    + "sk-should-never-appear is invalid\"}}"));
    OpenAiClient client = client(transport, 0);

    OpenAiException error =
        assertThrows(
            OpenAiException.class,
            () -> client.review("sk-should-never-appear", "gpt-5.6", "prompt"));

    assertEquals(401, error.statusCode());
    assertTrue(error.getMessage().contains("invalid_api_key"));
    assertTrue(error.getMessage().contains("The API key [redacted] is invalid"));
    assertFalse(error.getMessage().contains("sk-should-never-appear"));
  }

  @Test
  void redactsCredentialsBeforeTruncatingEvenWhenAKeyCrossesTheCutoff() {
    String apiKey = "sk-" + "A".repeat(120);
    String message = "x".repeat(480) + apiKey + " trailing";
    JsonObject errorObject = new JsonObject();
    errorObject.addProperty("code", "bad_key");
    errorObject.addProperty("message", message);
    JsonObject root = new JsonObject();
    root.add("error", errorObject);
    OpenAiClient client = client(new FakeTransport(response(401, root.toString())), 0);

    OpenAiException error =
        assertThrows(OpenAiException.class, () -> client.review(apiKey, "gpt-5.6", "prompt"));

    assertFalse(error.getMessage().contains(apiKey));
    assertFalse(error.getMessage().contains(apiKey.substring(0, 16)));
    assertTrue(error.getMessage().contains("[redacted]"));
  }

  @Test
  void redactsGenericBearerAndSkLikeCredentialsAndThePrompt() {
    String prompt = "private prompt that must not escape";
    JsonObject errorObject = new JsonObject();
    errorObject.addProperty("code", "bad_request");
    errorObject.addProperty(
        "message",
        "Saw Bearer unrelated-secret-token-12345 and sk-proj-othersecret123456 and " + prompt);
    JsonObject root = new JsonObject();
    root.add("error", errorObject);
    OpenAiClient client = client(new FakeTransport(response(400, root.toString())), 0);

    OpenAiException error =
        assertThrows(
            OpenAiException.class, () -> client.review("different-key", "gpt-5.6", prompt));

    assertFalse(error.getMessage().contains("unrelated-secret-token"));
    assertFalse(error.getMessage().contains("sk-proj-othersecret"));
    assertFalse(error.getMessage().contains(prompt));
  }

  @Test
  void malformedAndUnstructuredErrorBodiesBecomeGenericSafeErrors() {
    for (String body :
        List.of(
            "not-json raw upstream body sk-secret-leak123456",
            "[]",
            "{\"error\":[]}",
            "{\"error\":{\"code\":{},\"message\":[]}}")) {
      OpenAiClient client = client(new FakeTransport(response(500, body)), 0);

      OpenAiException error =
          assertThrows(
              OpenAiException.class,
              () -> client.review("sk-secret", "gpt-5.6", "private prompt"),
              body);

      assertEquals(500, error.statusCode(), body);
      assertEquals("OpenAI request failed", error.getMessage(), body);
    }
  }

  @Test
  void responseSubscriberCapsUtf8BytesBeforeAccumulatingThem() {
    HttpResponse.BodySubscriber<String> accepted = OpenAiClient.limitedUtf8Subscriber(4);
    TrackingSubscription acceptedSubscription = new TrackingSubscription();
    accepted.onSubscribe(acceptedSubscription);
    accepted.onNext(List.of(ByteBuffer.wrap("éé".getBytes(StandardCharsets.UTF_8))));
    accepted.onComplete();
    assertEquals("éé", accepted.getBody().toCompletableFuture().join());
    assertFalse(acceptedSubscription.cancelled);

    HttpResponse.BodySubscriber<String> rejected = OpenAiClient.limitedUtf8Subscriber(4);
    TrackingSubscription rejectedSubscription = new TrackingSubscription();
    rejected.onSubscribe(rejectedSubscription);
    rejected.onNext(List.of(ByteBuffer.wrap("ééx".getBytes(StandardCharsets.UTF_8))));

    CompletionException error =
        assertThrows(
            CompletionException.class, () -> rejected.getBody().toCompletableFuture().join());
    assertTrue(error.getCause().getMessage().contains("size limit"));
    assertTrue(rejectedSubscription.cancelled);
  }

  @Test
  void operationDeadlineIsCappedAtSixtySecondsAndShrinksAcrossRetries() throws Exception {
    MutableTimeSource time = new MutableTimeSource();
    TimedTransport cappedTransport =
        new TimedTransport(time, new TimedResult(Duration.ZERO, assistantResponse("ok")));
    OpenAiClient cappedClient =
        new OpenAiClient(
            cappedTransport,
            URI.create("https://api.openai.com/v1/"),
            Duration.ofMinutes(5),
            0,
            time::advance,
            time);

    assertEquals("ok", cappedClient.review("sk-secret", "gpt-5.6", "prompt"));
    assertEquals(Duration.ofSeconds(60), cappedTransport.requests.getFirst().timeout());

    MutableTimeSource retryTime = new MutableTimeSource();
    TimedTransport retryTransport =
        new TimedTransport(
            retryTime,
            new TimedResult(
                Duration.ofSeconds(4),
                new OpenAiClient.Result(429, "{}", Map.of("Retry-After", List.of("2")))),
            new TimedResult(Duration.ZERO, assistantResponse("retried")));
    OpenAiClient retryClient =
        new OpenAiClient(
            retryTransport,
            URI.create("https://api.openai.com/v1/"),
            Duration.ofSeconds(10),
            1,
            retryTime::advance,
            retryTime);

    assertEquals("retried", retryClient.review("sk-secret", "gpt-5.6", "prompt"));
    assertEquals(
        List.of(Duration.ofSeconds(10), Duration.ofSeconds(4)),
        retryTransport.requests.stream().map(OpenAiClient.Request::timeout).toList());
  }

  @Test
  void operationDeadlineNeverSleepsPastItsBudget() {
    MutableTimeSource time = new MutableTimeSource();
    TimedTransport transport =
        new TimedTransport(
            time,
            new TimedResult(
                Duration.ZERO,
                new OpenAiClient.Result(429, "{}", Map.of("Retry-After", List.of("5")))));
    List<Duration> sleeps = new ArrayList<>();
    OpenAiClient client =
        new OpenAiClient(
            transport,
            URI.create("https://api.openai.com/v1/"),
            Duration.ofSeconds(1),
            1,
            delay -> {
              sleeps.add(delay);
              time.advance(delay);
            },
            time);

    OpenAiException error =
        assertThrows(OpenAiException.class, () -> client.review("sk-secret", "gpt-5.6", "prompt"));

    assertEquals(504, error.statusCode());
    assertEquals("OpenAI operation timed out", error.getMessage());
    assertEquals(OpenAiException.FailureKind.LOCAL, error.failureKind());
    assertTrue(sleeps.isEmpty());
    assertEquals(1, transport.requests.size());
  }

  @Test
  void honorsAShorterCallerSuppliedOperationBudget() throws Exception {
    FakeTransport transport = new FakeTransport(assistantResponse("ok"));
    OpenAiClient client = client(transport, 0);

    assertEquals("ok", client.review("sk-secret", "gpt-5.6", "prompt", Duration.ofSeconds(7)));

    Duration applied = transport.requests.getFirst().timeout();
    assertTrue(applied.compareTo(Duration.ofSeconds(7)) <= 0);
    assertTrue(applied.compareTo(Duration.ofSeconds(6)) > 0);
  }

  @Test
  void rejectsResponsesWithoutAssistantOutputText() {
    FakeTransport transport =
        new FakeTransport(response(200, "{\"status\":\"completed\",\"output\":[]}"));
    OpenAiClient client = client(transport, 0);

    OpenAiException error =
        assertThrows(OpenAiException.class, () -> client.review("sk-secret", "gpt-5.6", "prompt"));

    assertEquals(502, error.statusCode());
    assertEquals("OpenAI response contained no assistant text", error.getMessage());
  }

  @Test
  void rejectsIncompleteResponsesInsteadOfPresentingPartialTextAsComplete() {
    OpenAiClient client =
        client(
            new FakeTransport(
                response(
                    200,
                    "{\"status\":\"incomplete\",\"incomplete_details\":{\"reason\":\"max_output_tokens\"},\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"partial"
                        + " finding\"}]}]}")),
            0);

    OpenAiException error =
        assertThrows(OpenAiException.class, () -> client.review("sk-secret", "gpt-5.6", "prompt"));

    assertEquals(502, error.statusCode());
    assertEquals("OpenAI response was incomplete", error.getMessage());
    assertFalse(error.getMessage().contains("partial finding"));
    assertEquals(OpenAiException.FailureKind.REQUEST, error.failureKind());
    assertFalse(error.tripsSharedCircuit());
  }

  @Test
  void reportsCompletedRefusalsWithAFixedSafeMessage() {
    OpenAiClient client =
        client(
            new FakeTransport(
                response(
                    200,
                    "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"refusal\",\"refusal\":\"provider"
                        + " detail must stay private\"}]}]}")),
            0);

    OpenAiException error =
        assertThrows(OpenAiException.class, () -> client.review("sk-secret", "gpt-5.6", "prompt"));

    assertEquals(422, error.statusCode());
    assertEquals("OpenAI declined this review request", error.getMessage());
    assertFalse(error.getMessage().contains("provider detail"));
  }

  private static OpenAiClient client(FakeTransport transport, int maxRetries) {
    return new OpenAiClient(
        transport,
        URI.create("https://api.openai.com/v1/"),
        Duration.ofSeconds(60),
        maxRetries,
        ignored -> {});
  }

  private static OpenAiClient.Result response(int status, String body) {
    return new OpenAiClient.Result(status, body, Map.of());
  }

  private static OpenAiClient.Result assistantResponse(String text) {
    return response(
        200,
        "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\""
            + text
            + "\"}]}]}");
  }

  private static final class FakeTransport implements OpenAiClient.Transport {
    private final Deque<OpenAiClient.Result> results = new ArrayDeque<>();
    private final List<OpenAiClient.Request> requests = new ArrayList<>();

    FakeTransport(OpenAiClient.Result... results) {
      this.results.addAll(List.of(results));
    }

    @Override
    public OpenAiClient.Result send(OpenAiClient.Request request) {
      requests.add(request);
      return results.removeFirst();
    }
  }

  private record TimedResult(Duration elapsed, OpenAiClient.Result result) {}

  private static final class TimedTransport implements OpenAiClient.Transport {
    private final MutableTimeSource time;
    private final Deque<TimedResult> results = new ArrayDeque<>();
    private final List<OpenAiClient.Request> requests = new ArrayList<>();

    TimedTransport(MutableTimeSource time, TimedResult... results) {
      this.time = time;
      this.results.addAll(List.of(results));
    }

    @Override
    public OpenAiClient.Result send(OpenAiClient.Request request) {
      requests.add(request);
      TimedResult result = results.removeFirst();
      time.advance(result.elapsed());
      return result.result();
    }
  }

  private static final class MutableTimeSource implements OpenAiClient.TimeSource {
    private long nanos;

    @Override
    public long nanoTime() {
      return nanos;
    }

    void advance(Duration duration) {
      nanos += duration.toNanos();
    }
  }

  private static final class TrackingSubscription implements Flow.Subscription {
    private boolean cancelled;

    @Override
    public void request(long n) {}

    @Override
    public void cancel() {
      cancelled = true;
    }
  }
}
