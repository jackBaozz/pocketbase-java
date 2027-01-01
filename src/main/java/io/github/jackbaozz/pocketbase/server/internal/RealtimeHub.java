package io.github.jackbaozz.pocketbase.server.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

/** In-memory SSE broker for PocketBase-style realtime record events. */
public final class RealtimeHub {
  private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(30);
  private static final int MAX_CLIENTS = 1000;
  private static final int MAX_CLIENTS_PER_IP = 100;
  private static final long MAX_CONNECTION_NANOS = Duration.ofMinutes(30).toNanos();
  private static final long OAUTH2_IDLE_NANOS = Duration.ofMinutes(5).toNanos();
  private static final long OAUTH2_CONFIRM_WINDOW_NANOS = Duration.ofMinutes(3).toNanos();
  private static final int OAUTH2_CONFIRM_MAX_ATTEMPTS = 3;
  private static final int OAUTH2_MAX_PENDING = 16;
  private static final int OAUTH2_MAX_PENDING_CODE_CHARS = 64 * 1024;
  private static final String OAUTH2_TOPIC = "@oauth2";

  private final ObjectMapper mapper;
  private final Map<String, Client> clients = new ConcurrentHashMap<>();
  private final AtomicBoolean closed = new AtomicBoolean();

  public RealtimeHub(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  public void connect(HttpExchange exchange) throws IOException {
    connect(exchange, "");
  }

  public void connect(HttpExchange exchange, String remoteIp) throws IOException {
    if (closed.get()) {
      throw new ApiException(503, "Realtime service is shutting down.");
    }
    String clientId = IdGenerator.realtimeClientId();
    Client client = new Client(clientId, exchange.getResponseBody(), remoteIp);
    synchronized (clients) {
      if (closed.get()) {
        throw new ApiException(503, "Realtime service is shutting down.");
      }
      if (clients.size() >= MAX_CLIENTS) {
        throw new ApiException(503, "Realtime service is temporarily at capacity.");
      }
      if (!client.remoteIp.isBlank()
          && clients.values().stream()
              .filter(existing -> client.remoteIp.equals(existing.remoteIp))
              .count() >= MAX_CLIENTS_PER_IP) {
        throw new ApiException(429, "Too many realtime connections from this address.");
      }
      clients.put(clientId, client);
    }

    try {
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
      exchange.getResponseHeaders().set("Cache-Control", "no-cache");
      exchange.getResponseHeaders().set("Connection", "keep-alive");
      exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
      exchange.sendResponseHeaders(200, 0);
      try {
        client.send("PB_CONNECT", Map.of("clientId", clientId), clientId);
      } catch (IOException ignored) {
        return;
      }
      while (!Thread.currentThread().isInterrupted() && client.awaitHeartbeat()) {
        try {
          client.comment("keepalive");
        } catch (IOException ignored) {
          break;
        }
      }
    } finally {
      synchronized (clients) {
        clients.remove(clientId);
      }
      client.close();
    }
  }

  public void subscribe(String clientId, List<String> topics, RequestPrincipal principal) {
    subscribe(clientId, topics, SubscriptionOptions.empty(), principal);
  }

  public void subscribe(
      String clientId,
      List<String> topics,
      SubscriptionOptions options,
      RequestPrincipal principal) {
    subscribe(clientId, topics, options, principal, null);
  }

  void subscribe(String clientId, List<String> topics, SubscriptionOptions options,
      RequestPrincipal principal, String fetchSite) {
    Client client = clients.get(clientId);
    if (client == null) {
      throw new ApiException(404, "Missing or invalid client id.");
    }
    List<String> requested = topics == null ? List.of() : topics;
    Set<Subscription> subscriptions = new LinkedHashSet<>();
    for (String topic : requested) {
      if (topic == null || topic.isBlank()) {
        continue;
      }
      subscriptions.add(Subscription.parse(topic, mapper).merge(options));
    }
    client.setSubscriptions(subscriptions, principal, fetchSite);
  }

  OAuth2Result oauth2Redirect(
      String clientId, String remoteIp, String code, String error, String appleUser) {
    Client client = clients.get(clientId);
    return client == null ? OAuth2Result.INVALID_CLIENT
        : client.oauth2Redirect(remoteIp, new OAuth2Callback(code, error), appleUser);
  }

  OAuth2Result confirmOAuth2Redirect(String clientId, String remoteIp, String key) {
    Client client = clients.get(clientId);
    return client == null ? OAuth2Result.INVALID_CLIENT : client.confirmOAuth2Redirect(remoteIp, key);
  }

  record OAuth2Result(boolean success, String confirmationKey, String connectionIp, String warning) {
    static final OAuth2Result INVALID_CLIENT = result(false, "Missing or invalid OAuth2 subscription client.");

    static OAuth2Result result(boolean success, String warning) {
      return new OAuth2Result(success, "", "", warning);
    }
  }

  public SubscriptionOptions parseSubscriptionOptions(String options) {
    return SubscriptionOptions.parse(options, mapper);
  }

  public void publish(
      String collectionName,
      String collectionId,
      String recordId,
      String action,
      BiFunction<Subscription, RequestPrincipal, Map<String, Object>> recordFactory) {
    if (closed.get()) {
      return;
    }
    for (Client client : new ArrayList<>(clients.values())) {
      ClientSubscriptions state = client.state;
      for (Subscription subscription : state.topics()) {
        if (!subscription.matches(collectionName, collectionId, recordId)) {
          continue;
        }
        Map<String, Object> record = recordFactory.apply(subscription, state.principal());
        if (record == null) {
          continue;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", action);
        payload.put("record", record);
        try {
          client.send(subscription.topic(), payload, null);
        } catch (IOException e) {
          client.close();
          clients.remove(client.id());
          break;
        }
      }
    }
  }

  /** Closes every active SSE stream and wakes heartbeat waiters. */
  public void close() {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    List<Client> active;
    synchronized (clients) {
      active = new ArrayList<>(clients.values());
      clients.clear();
    }
    for (Client client : active) {
      client.close();
    }
  }

  public record SubscriptionOptions(Map<String, String> query, Map<String, String> headers) {
    static SubscriptionOptions empty() {
      return new SubscriptionOptions(Map.of(), Map.of());
    }

    static SubscriptionOptions parse(String rawOptions, ObjectMapper mapper) {
      if (rawOptions == null || rawOptions.isBlank()) {
        return empty();
      }
      JsonNode options;
      try {
        options = mapper.readTree(rawOptions);
      } catch (IOException e) {
        throw new ApiException(
            400,
            "Failed to subscribe.",
            ApiErrors.invalidField("options", "Invalid realtime subscription options."));
      }
      if (options == null || !options.isObject()) {
        throw new ApiException(
            400,
            "Failed to subscribe.",
            ApiErrors.invalidField("options", "Realtime subscription options must be an object."));
      }

      Map<String, String> query = new LinkedHashMap<>();
      Map<String, String> headers = new LinkedHashMap<>();
      mergeObject(options.get("query"), mapper, query);
      mergeObject(options.get("headers"), mapper, headers);
      return new SubscriptionOptions(Map.copyOf(query), Map.copyOf(headers));
    }

    private static void mergeObject(
        JsonNode node, ObjectMapper mapper, Map<String, String> target) {
      if (node == null || node.isNull()) {
        return;
      }
      if (!node.isObject()) {
        throw new ApiException(
            400,
            "Failed to subscribe.",
            ApiErrors.invalidField(
                "options", "Realtime subscription options query and headers must be objects."));
      }
      node.fields()
          .forEachRemaining(
              entry -> target.put(entry.getKey(), stringify(entry.getValue(), mapper)));
    }

    private static String stringify(JsonNode value, ObjectMapper mapper) {
      if (value == null || value.isNull()) {
        return "";
      }
      if (value.isValueNode()) {
        return value.asText("");
      }
      try {
        return mapper.writeValueAsString(value);
      } catch (IOException e) {
        throw new ApiException(
            400,
            "Failed to subscribe.",
            ApiErrors.invalidField("options", "Invalid realtime subscription options."));
      }
    }
  }

  public record Subscription(
      String topic,
      String collection,
      String recordId,
      boolean wildcard,
      Map<String, String> query,
      Map<String, String> headers) {
    static Subscription parse(String topic, ObjectMapper mapper) {
      String[] pieces = topic.split("\\?", 2);
      String target = pieces[0];
      int slash = target.indexOf('/');
      if (slash <= 0 || slash == target.length() - 1) {
        return new Subscription(topic, target, "", false, Map.of(), Map.of());
      }
      String collection = target.substring(0, slash);
      String record = target.substring(slash + 1);
      Map<String, String> query =
          pieces.length == 2 ? parseQuery(pieces[1]) : new LinkedHashMap<>();
      Map<String, String> headers = new LinkedHashMap<>();
      String options = query.remove("options");
      if (options != null && !options.isBlank()) {
        SubscriptionOptions parsed = SubscriptionOptions.parse(options, mapper);
        query.putAll(parsed.query());
        headers.putAll(parsed.headers());
      }
      return new Subscription(
          topic, collection, record, "*".equals(record), Map.copyOf(query), Map.copyOf(headers));
    }

    Subscription merge(SubscriptionOptions inherited) {
      if (inherited == null || (inherited.query().isEmpty() && inherited.headers().isEmpty())) {
        return this;
      }
      Map<String, String> mergedQuery = new LinkedHashMap<>(inherited.query());
      mergedQuery.putAll(query);
      Map<String, String> mergedHeaders = new LinkedHashMap<>(inherited.headers());
      mergedHeaders.putAll(headers);
      return new Subscription(
          topic,
          collection,
          recordId,
          wildcard,
          Map.copyOf(mergedQuery),
          Map.copyOf(mergedHeaders));
    }

    boolean matches(String collectionName, String collectionId, String changedRecordId) {
      boolean collectionMatches =
          collection.equals(collectionName) || collection.equals(collectionId);
      if (!collectionMatches) {
        return false;
      }
      return wildcard || recordId.equals(changedRecordId);
    }

    public String filter() {
      return query.get("filter");
    }

    private static Map<String, String> parseQuery(String query) {
      Map<String, String> values = new LinkedHashMap<>();
      if (query == null || query.isBlank()) {
        return values;
      }
      for (String pair : query.split("&")) {
        if (pair.isBlank()) {
          continue;
        }
        int split = pair.indexOf('=');
        String key = split >= 0 ? pair.substring(0, split) : pair;
        String value = split >= 0 ? pair.substring(split + 1) : "";
        values.put(decode(key), decode(value));
      }
      return values;
    }

    private static String decode(String value) {
      return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
  }

  private record ClientSubscriptions(Set<Subscription> topics, RequestPrincipal principal) {
  }

  private record OAuth2Callback(String code, String error) {
    boolean succeeded() {
      return !code.isEmpty() && error.isEmpty();
    }
  }

  private record ConfirmationWindow(long startedAtNanos, int attempts) {
  }

  private final class Client {
    private final String id;
    private final OutputStream output;
    private final String remoteIp;
    private final long startedAtNanos = System.nanoTime();
    private volatile long lastActivity = startedAtNanos;
    private boolean requireConfirmation;
    private final CountDownLatch closed = new CountDownLatch(1);
    private final AtomicBoolean closedOnce = new AtomicBoolean();
    private final Object subscriptionLock = new Object();
    private volatile ClientSubscriptions state = new ClientSubscriptions(Set.of(), null);
    private final Map<String, OAuth2Callback> pendingConfirmations = new LinkedHashMap<>();
    private final Map<String, ConfirmationWindow> confirmationAttempts = new LinkedHashMap<>();

    private Client(String id, OutputStream output, String remoteIp) {
      this.id = id;
      this.output = output;
      this.remoteIp = remoteIp == null ? "" : remoteIp;
    }

    String id() {
      return id;
    }

    void setSubscriptions(Set<Subscription> subscriptions, RequestPrincipal principal, String fetchSite) {
      synchronized (subscriptionLock) {
        if (state.principal() != null && !samePrincipal(state.principal(), principal)) {
          throw new ApiException(
              403,
              "The current and the previous request authorization don't match.");
        }
        state = new ClientSubscriptions(Set.copyOf(subscriptions), principal);
        requireConfirmation = fetchSite != null && !fetchSite.isEmpty()
            && !"same-origin".equals(fetchSite) && !"same-site".equals(fetchSite);
        if (!hasOAuth2Subscription()) {
          pendingConfirmations.clear();
        }
      }
    }

    OAuth2Result oauth2Redirect(String candidateIp, OAuth2Callback callback, String appleUser) {
      String warning = null;
      synchronized (subscriptionLock) {
        if (!hasOAuth2Subscription()) {
          return OAuth2Result.INVALID_CLIENT;
        }
        if (callback.succeeded()) {
          if (!appleUser.isEmpty() && !OAuth2Support.storeAppleRedirectName(mapper, callback.code(), appleUser)) {
            warning = "OAuth2 redirect did not provide a usable Apple profile name.";
          }
          // Compare against the original SSE connection, not a later subscription update.
          if (requireConfirmation || (!remoteIp.isEmpty() && !remoteIp.equals(candidateIp))) {
            int codeLength = callback.code().length();
            if (codeLength > OAUTH2_MAX_PENDING_CODE_CHARS) {
              return OAuth2Result.result(false, "OAuth2 redirect code is too large to await confirmation.");
            }
            // Pending codes come from unauthenticated callbacks. Bound retained data independently
            // of the HTTP body limit and keep the freshest confirmations when at capacity.
            int pendingChars = pendingConfirmations.values().stream().mapToInt(data -> data.code().length()).sum();
            while (pendingConfirmations.size() >= OAUTH2_MAX_PENDING
                || pendingChars + codeLength > OAUTH2_MAX_PENDING_CODE_CHARS) {
              String oldest = pendingConfirmations.keySet().iterator().next();
              pendingChars -= pendingConfirmations.remove(oldest).code().length();
            }
            String key = IdGenerator.secret();
            pendingConfirmations.put(key, callback);
            return new OAuth2Result(false, key, remoteIp, warning);
          }
        }
        consumeOAuth2Subscription();
      }
      return deliverOAuth2Callback(callback, warning);
    }

    OAuth2Result confirmOAuth2Redirect(String candidateIp, String key) {
      OAuth2Callback callback;
      String warning = null;
      synchronized (subscriptionLock) {
        if (!hasOAuth2Subscription()) {
          return OAuth2Result.INVALID_CLIENT;
        }
        if (!allowConfirmation(candidateIp)) {
          warning = "OAuth2 redirect confirm - internal rate limit reached.";
          callback = new OAuth2Callback("", "Too many attempts, please try again later.");
        } else if (key.isEmpty()) {
          callback = new OAuth2Callback("", "Cancelled authentication.");
        } else {
          callback = pendingConfirmations.getOrDefault(
              key, new OAuth2Callback("", "Missing or invalid OAuth2 client data."));
        }
        consumeOAuth2Subscription();
      }
      return deliverOAuth2Callback(callback, warning);
    }

    private boolean hasOAuth2Subscription() {
      return !closedOnce.get()
          && state.topics().stream().anyMatch(subscription -> OAUTH2_TOPIC.equals(subscription.topic()));
    }

    private void consumeOAuth2Subscription() {
      Set<Subscription> remaining = new LinkedHashSet<>(state.topics());
      remaining.removeIf(subscription -> OAUTH2_TOPIC.equals(subscription.topic()));
      state = new ClientSubscriptions(Set.copyOf(remaining), state.principal());
      pendingConfirmations.clear();
    }

    private boolean allowConfirmation(String candidateIp) {
      if (candidateIp.isEmpty()) {
        return true;
      }
      long now = System.nanoTime();
      confirmationAttempts.values().removeIf(
          window -> now - window.startedAtNanos() >= OAUTH2_CONFIRM_WINDOW_NANOS);
      ConfirmationWindow window = confirmationAttempts.get(candidateIp);
      if (window != null && window.attempts() >= OAUTH2_CONFIRM_MAX_ATTEMPTS) {
        return false;
      }
      confirmationAttempts.put(candidateIp, window == null
          ? new ConfirmationWindow(now, 1)
          : new ConfirmationWindow(window.startedAtNanos(), window.attempts() + 1));
      return true;
    }

    private OAuth2Result deliverOAuth2Callback(OAuth2Callback callback, String warning) {
      Map<String, Object> payload = new LinkedHashMap<>();
      payload.put("state", id);
      payload.put("code", callback.code());
      if (!callback.error().isEmpty()) {
        payload.put("error", callback.error());
      }
      // The callback is consumed before writing so a slow stream cannot stall subscription updates.
      try {
        send(OAUTH2_TOPIC, payload, null);
      } catch (IOException e) {
        clients.remove(id, this);
        close();
        return OAuth2Result.result(false, "Failed to deliver OAuth2 redirect to the subscription client.");
      }
      if (warning == null && !callback.succeeded()) {
        warning = "OAuth2 redirect returned an error or no code.";
      }
      return OAuth2Result.result(callback.succeeded(), warning);
    }

    private boolean samePrincipal(RequestPrincipal left, RequestPrincipal right) {
      if (left == null || right == null) {
        return left == right;
      }
      return left.superuser() == right.superuser()
          && Objects.equals(left.id(), right.id())
          && Objects.equals(left.collectionId(), right.collectionId())
          && Objects.equals(left.collectionName(), right.collectionName());
    }

    private long remainingNanos() {
      long now = System.nanoTime();
      long remaining = MAX_CONNECTION_NANOS - (now - startedAtNanos);
      return hasOAuth2Subscription()
          ? Math.min(remaining, OAUTH2_IDLE_NANOS - (now - lastActivity)) : remaining;
    }

    boolean awaitHeartbeat() {
      try {
        long remaining = remainingNanos();
        if (remaining <= 0) {
          return false;
        }
        return !closed.await(Math.min(remaining, HEARTBEAT_INTERVAL.toNanos()), TimeUnit.NANOSECONDS)
            && remainingNanos() > 0;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }

    synchronized void send(String event, Object data, String id) throws IOException {
      if (id != null && !id.isBlank()) {
        output.write(("id: " + id + "\n").getBytes(StandardCharsets.UTF_8));
      }
      output.write(("event: " + event + "\n").getBytes(StandardCharsets.UTF_8));
      output.write(
          ("data: " + mapper.writeValueAsString(data) + "\n\n").getBytes(StandardCharsets.UTF_8));
      output.flush();
      if (!hasOAuth2Subscription()) {
        lastActivity = System.nanoTime();
      }
    }

    synchronized void comment(String message) throws IOException {
      output.write((": " + message + "\n\n").getBytes(StandardCharsets.UTF_8));
      output.flush();
    }

    void close() {
      if (!closedOnce.compareAndSet(false, true)) {
        return;
      }
      closed.countDown();
      try {
        output.close();
      } catch (IOException ignored) {
        // connection already closed
      }
    }
  }
}
