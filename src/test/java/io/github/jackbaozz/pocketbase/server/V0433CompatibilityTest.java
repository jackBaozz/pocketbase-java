package io.github.jackbaozz.pocketbase.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class V0433CompatibilityTest {
  private static final String PASSWORD = "Fixture_password_741";
  private static final String READER = "reader@example.test";
  private static final String BOUNDARY = "pb-v0433-boundary";

  @TempDir
  Path dataDir;
  private LocalPocketBase server;
  private final HttpClient client = HttpClient.newHttpClient();
  private final ObjectMapper mapper = new ObjectMapper();
  private String admin;

  @BeforeEach
  void start() throws Exception {
    server = TestDatabaseFactory.start(new ServerConfig("127.0.0.1", 0, dataDir, null, null, null));
    request(
        "POST",
        "/api/bootstrap/superuser",
        null,
        Map.of("email", "admin@example.test", "password", PASSWORD));
    admin = login("_superusers", "admin@example.test").path("token").asText();
  }

  @AfterEach
  void close() {
    if (server != null) {
      server.close();
    }
  }

  @Test
  void createsRecordWithMultipleFileFieldsAndProtectsExistingFilesFromInvalidOrDuplicateIds()
      throws Exception {
    JsonNode collection =
        request(
            "POST",
            "/api/collections",
            admin,
            Map.of(
                "name", "v0433_assets",
                "listRule", "",
                "viewRule", "",
                "createRule", "",
                "updateRule", "",
                "fields",
                List.of(
                    Map.of("name", "title", "type", "text"),
                    Map.of("name", "cover", "type", "file", "maxSelect", 1),
                    Map.of("name", "attachments", "type", "file", "maxSelect", 3))));
    String collectionId = id(collection);

    // v0.43.3 regression: creating a record with multiple file fields writes to the same dir.
    HttpResponse<String> createdResp =
        multipartRequest(
            "POST",
            "/api/collections/v0433_assets/records",
            null,
            List.of(new TextPart("title", "multi-file")),
            List.of(
                new FilePart("cover", "cover.txt", "text/plain", "cover-bytes"),
                new FilePart("attachments", "a1.txt", "text/plain", "att-1"),
                new FilePart("attachments", "a2.txt", "text/plain", "att-2")));
    assertEquals(200, createdResp.statusCode(), createdResp.body());
    JsonNode created = mapper.readTree(createdResp.body());
    String firstId = id(created);
    String firstCover = created.path("cover").asText();
    JsonNode attachments = created.path("attachments");
    assertFalse(firstCover.isBlank());
    assertEquals(2, attachments.size());
    String att1 = attachments.get(0).asText();
    String att2 = attachments.get(1).asText();

    assertEquals("cover-bytes", downloadFile(collectionId, firstId, firstCover));
    assertEquals("att-1", downloadFile(collectionId, firstId, att1));
    assertEquals("att-2", downloadFile(collectionId, firstId, att2));

    // Duplicate IDs (exact and different case) must fail before touching existing files.
    for (String candidateId : List.of(firstId, firstId.toUpperCase(Locale.ROOT))) {
      HttpResponse<String> dupResp =
          multipartRequest(
              "POST",
              "/api/collections/v0433_assets/records",
              null,
              List.of(
                  new TextPart("id", candidateId),
                  new TextPart("title", "duplicate"),
                  new TextPart("cover-", firstCover)),
              List.of(new FilePart("cover", "replace.txt", "text/plain", "overwrite")));
      assertEquals(400, dupResp.statusCode(), () -> candidateId + ": " + dupResp.body());
      assertTrue(mapper.readTree(dupResp.body()).path("data").has("id"), dupResp.body());
    }
    assertEquals("cover-bytes", downloadFile(collectionId, firstId, firstCover));
    assertEquals("att-1", downloadFile(collectionId, firstId, att1));
    assertEquals("att-2", downloadFile(collectionId, firstId, att2));

    // Invalid, path traversal, reserved, and whitespace-only IDs must fail cleanly.
    Path collectionStorage = dataDir.resolve("storage").resolve(collectionId);
    for (String badId : List.of("../escape", "sub/dir", "..", "CON", "   ")) {
      HttpResponse<String> badResp =
          multipartRequest(
              "POST",
              "/api/collections/v0433_assets/records",
              null,
              List.of(new TextPart("id", badId), new TextPart("title", "bad")),
              List.of(new FilePart("cover", "bad.txt", "text/plain", "bad")));
      assertEquals(400, badResp.statusCode(), () -> badId + ": " + badResp.body());
      assertTrue(mapper.readTree(badResp.body()).path("data").has("id"), badResp.body());
    }
    assertFalse(Files.exists(dataDir.resolve("storage").resolve("escape")));
    try (var dirs = Files.list(collectionStorage)) {
      List<String> names = dirs.map(path -> path.getFileName().toString()).toList();
      assertEquals(List.of(firstId), names);
    }

    // Cross-record file removal traversal must not touch another record's file.
    JsonNode second =
        request("POST", "/api/collections/v0433_assets/records", null, Map.of("title", "second"));
    String secondId = id(second);
    request(
        "PATCH",
        "/api/collections/v0433_assets/records/" + secondId,
        null,
        Map.of("cover-", "../" + firstId + "/" + firstCover));
    assertEquals("cover-bytes", downloadFile(collectionId, firstId, firstCover));

    // 4-segment batch PUT upsert reads body.id and updates cleanly.
    JsonNode batchCreate =
        request(
            "POST",
            "/api/batch",
            admin,
            Map.of(
                "requests",
                List.of(
                    Map.of(
                        "method", "PUT",
                        "url", "/api/collections/v0433_assets/records",
                        "body", Map.of("id", "batch_upsert_v0433", "title", "initial")))));
    assertEquals("batch_upsert_v0433", id(batchCreate.get(0).path("body")));
    JsonNode batchUpdate =
        request(
            "POST",
            "/api/batch",
            admin,
            Map.of(
                "requests",
                List.of(
                    Map.of(
                        "method", "PUT",
                        "url", "/api/collections/v0433_assets/records",
                        "body", Map.of("id", "batch_upsert_v0433", "title", "updated")))));
    assertEquals("updated", batchUpdate.get(0).path("body").path("title").asText());

    // Failing batch with uploaded file rolls back DB row, file, and empty record dir.
    String batchPayload =
        mapper.writeValueAsString(
            Map.of(
                "requests",
                List.of(
                    Map.of(
                        "method", "POST",
                        "url", "/api/collections/v0433_assets/records",
                        "body", Map.of("id", "batch_fail_file", "title", "will-rollback")),
                    Map.of(
                        "method", "PATCH",
                        "url", "/api/collections/v0433_assets/records/does_not_exist_v0433",
                        "body", Map.of("title", "fail")))));
    HttpResponse<String> failedBatch =
        multipartRequest(
            "POST",
            "/api/batch",
            admin,
            List.of(new TextPart("@jsonPayload", batchPayload)),
            List.of(new FilePart("requests.0.cover", "rollback.txt", "text/plain", "temp")));
    assertEquals(400, failedBatch.statusCode(), failedBatch.body());
    HttpResponse<String> rolledBackGet =
        rawRequest("GET", "/api/collections/v0433_assets/records/batch_fail_file", admin, null);
    assertEquals(404, rolledBackGet.statusCode(), rolledBackGet.body());
    assertTrue(Files.notExists(collectionStorage.resolve("batch_fail_file")));
  }

  @Test
  void dbOptimizeCronUsesTwiceDailyScheduleAndAnalyzesAllSqliteTables() throws Exception {
    JsonNode crons = request("GET", "/api/crons", admin, null);
    boolean matched = false;
    for (JsonNode job : crons) {
      if ("__pbDBOptimize__".equals(job.path("id").asText())) {
        assertEquals("0 */12 * * *", job.path("expression").asText());
        matched = true;
      }
    }
    assertTrue(matched, "Expected __pbDBOptimize__ cron job in " + crons);

    request(
        "POST",
        "/api/collections",
        admin,
        Map.of(
            "name", "v0433_indexed",
            "fields", List.of(Map.of("name", "title", "type", "text")),
            "indexes", List.of("CREATE INDEX idx_v0433_indexed_title ON v0433_indexed (title)")));
    request("POST", "/api/collections/v0433_indexed/records", admin, Map.of("title", "alpha"));
    request("POST", "/api/collections/v0433_indexed/records", admin, Map.of("title", "beta"));

    HttpResponse<String> runResp = rawRequest("POST", "/api/crons/__pbDBOptimize__", admin, null);
    assertEquals(204, runResp.statusCode(), runResp.body());

    Path sqliteDb = dataDir.resolve("pocketbase.db");
    if (Files.exists(sqliteDb)) {
      String stat = null;
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
      while (System.nanoTime() < deadline) {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + sqliteDb);
            Statement stmt = conn.createStatement()) {
          boolean hasStatTable;
          try (ResultSet tables =
              stmt.executeQuery(
                  "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_stat1'")) {
            hasStatTable = tables.next();
          }
          if (hasStatTable) {
            try (ResultSet rs =
                stmt.executeQuery(
                    "SELECT stat FROM sqlite_stat1 "
                        + "WHERE tbl = 'v0433_indexed' AND idx = 'idx_v0433_indexed_title'")) {
              if (rs.next()) {
                stat = rs.getString(1);
                if (stat != null && !stat.isBlank()) {
                  break;
                }
              }
            }
          }
        }
        Thread.sleep(50);
      }
      assertNotNull(stat, "Expected sqlite_stat1 entry for idx_v0433_indexed_title");
      assertFalse(stat.isBlank());
    }
  }

  @Test
  void realtimeSubscriptionFilterAllowsHiddenFieldsOnlyForSuperusers() throws Exception {
    String teamsId =
        id(
            request(
                "POST",
                "/api/collections",
                admin,
                Map.of(
                    "name", "v0433_teams",
                    "listRule", "",
                    "viewRule", "",
                    "fields", List.of(Map.of("name", "label", "type", "text")))));
    String opsTeamId =
        id(request("POST", "/api/collections/v0433_teams/records", admin, Map.of("label", "ops")));
    request(
        "POST",
        "/api/collections",
        admin,
        Map.of(
            "name", "v0433_notes",
            "listRule", "",
            "viewRule", "",
            "fields",
            List.of(
                Map.of("name", "title", "type", "text"),
                Map.of("name", "secret", "type", "text", "hidden", true),
                Map.of(
                    "name", "internalTeam",
                    "type", "relation",
                    "collectionId", teamsId,
                    "hidden", true,
                    "maxSelect", 1))));
    request("POST", "/api/collections", admin, Map.of("name", "v0433_users", "type", "auth"));
    request(
        "POST",
        "/api/collections/v0433_users/records",
        admin,
        Map.of("email", READER, "password", PASSWORD, "passwordConfirm", PASSWORD));
    String userToken = login("v0433_users", READER).path("token").asText();

    SseClient superuserClient = SseClient.connect(client, server.baseUrl());
    SseClient userClient = SseClient.connect(client, server.baseUrl());
    SseClient filteredGuest = SseClient.connect(client, server.baseUrl());
    SseClient controlGuest = SseClient.connect(client, server.baseUrl());
    try {
      subscribe(
          superuserClient.clientId,
          admin,
          "v0433_notes/*",
          "secret = 'classified' && internalTeam.label = 'ops'");
      subscribe(userClient.clientId, userToken, "v0433_notes/*", "secret = 'classified'");
      subscribe(filteredGuest.clientId, null, "v0433_notes/*", "secret = 'classified'");
      subscribe(controlGuest.clientId, null, "v0433_notes/*", null);

      request(
          "POST",
          "/api/collections/v0433_notes/records",
          admin,
          Map.of("title", "public", "secret", "public", "internalTeam", opsTeamId));
      String matchingId =
          id(
              request(
                  "POST",
                  "/api/collections/v0433_notes/records",
                  admin,
                  Map.of("title", "secret", "secret", "classified", "internalTeam", opsTeamId)));

      // Synchronize on the unfiltered control client receiving both create events.
      assertNotNull(controlGuest.pollData(5, TimeUnit.SECONDS));
      assertNotNull(controlGuest.pollData(5, TimeUnit.SECONDS));

      JsonNode adminEvent = superuserClient.pollData(5, TimeUnit.SECONDS);
      assertNotNull(adminEvent, "Expected superuser to receive hidden-field filtered event");
      assertEquals("create", adminEvent.path("action").asText());
      assertEquals(matchingId, id(adminEvent.path("record")));
      assertEquals("classified", adminEvent.path("record").path("secret").asText());

      // Grace window to ensure no extra or unauthorized events arrive on any stream.
      assertNull(superuserClient.pollData(200, TimeUnit.MILLISECONDS));
      assertNull(userClient.pollData(200, TimeUnit.MILLISECONDS));
      assertNull(filteredGuest.pollData(200, TimeUnit.MILLISECONDS));
    } finally {
      superuserClient.close();
      userClient.close();
      filteredGuest.close();
      controlGuest.close();
    }
  }

  private void subscribe(String clientId, String token, String topic, String filter)
      throws Exception {
    Map<String, Object> body =
        filter == null
            ? Map.of("clientId", clientId, "subscriptions", List.of(topic))
            : Map.of(
                "clientId", clientId,
                "subscriptions", List.of(topic),
                "options", Map.of("query", Map.of("filter", filter)));
    HttpResponse<String> response = rawRequest("POST", "/api/realtime", token, body);
    assertEquals(204, response.statusCode(), response.body());
  }

  private String downloadFile(String collectionId, String recordId, String filename)
      throws Exception {
    HttpRequest req =
        HttpRequest.newBuilder(
            URI.create(
                server.baseUrl()
                    + "/api/files/"
                    + collectionId
                    + "/"
                    + recordId
                    + "/"
                    + filename))
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
    HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, resp.statusCode(), () -> filename + ": " + resp.body());
    return resp.body();
  }

  private HttpResponse<String> multipartRequest(
      String method,
      String path,
      String token,
      List<TextPart> textParts,
      List<FilePart> fileParts)
      throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (TextPart part : textParts) {
      out.write(("--" + BOUNDARY + "\r\n").getBytes(StandardCharsets.UTF_8));
      out.write(
          ("Content-Disposition: form-data; name=\"" + part.name + "\"\r\n\r\n")
              .getBytes(StandardCharsets.UTF_8));
      out.write(part.value.getBytes(StandardCharsets.UTF_8));
      out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }
    for (FilePart file : fileParts) {
      out.write(("--" + BOUNDARY + "\r\n").getBytes(StandardCharsets.UTF_8));
      out.write(
          ("Content-Disposition: form-data; name=\""
              + file.name
              + "\"; filename=\""
              + file.filename
              + "\"\r\n")
              .getBytes(StandardCharsets.UTF_8));
      out.write(("Content-Type: " + file.contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
      out.write(file.content.getBytes(StandardCharsets.UTF_8));
      out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }
    out.write(("--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));

    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create(server.baseUrl() + path))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY);
    if (token != null) {
      builder.header("Authorization", token);
    }
    builder.method(method, HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private JsonNode login(String collection, String email) throws Exception {
    return request(
        "POST",
        "/api/collections/" + collection + "/auth-with-password",
        null,
        Map.of("identity", email, "password", PASSWORD));
  }

  private static String id(JsonNode record) {
    return record.path("id").asText();
  }

  private JsonNode request(String method, String path, String token, Object body) throws Exception {
    HttpResponse<String> response = rawRequest(method, path, token, body);
    assertEquals(200, response.statusCode(), () -> method + " " + path + ": " + response.body());
    return mapper.readTree(response.body());
  }

  private HttpResponse<String> rawRequest(String method, String path, String token, Object body)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create(server.baseUrl() + path)).timeout(Duration.ofSeconds(10));
    if (token != null) {
      builder.header("Authorization", token);
    }
    if (body != null) {
      builder.header("Content-Type", "application/json");
    }
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
    return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  private record TextPart(String name, String value) {
  }

  private record FilePart(String name, String filename, String contentType, String content) {
  }

  private static final class SseClient implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final InputStream stream;
    private final Thread reader;
    private final BlockingQueue<SseEvent> eventQueue;
    final String clientId;

    private SseClient(
        InputStream stream, Thread reader, String clientId, BlockingQueue<SseEvent> eventQueue) {
      this.stream = stream;
      this.reader = reader;
      this.clientId = clientId;
      this.eventQueue = eventQueue;
    }

    static SseClient connect(HttpClient client, String baseUrl) throws Exception {
      HttpRequest req =
          HttpRequest.newBuilder(URI.create(baseUrl + "/api/realtime"))
              .timeout(Duration.ofSeconds(10))
              .GET()
              .build();
      HttpResponse<InputStream> response =
          client.send(req, HttpResponse.BodyHandlers.ofInputStream());
      assertEquals(200, response.statusCode());
      InputStream stream = response.body();
      BlockingQueue<SseEvent> queue = new LinkedBlockingQueue<>();
      Thread reader =
          new Thread(
              () -> {
                try (BufferedReader br =
                    new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                  String event = "";
                  StringBuilder data = new StringBuilder();
                  String line;
                  while ((line = br.readLine()) != null) {
                    if (line.isEmpty()) {
                      if (!data.isEmpty()) {
                        queue.offer(new SseEvent(event, data.toString()));
                      }
                      event = "";
                      data.setLength(0);
                    } else if (line.startsWith("event:")) {
                      event = line.substring("event:".length()).trim();
                    } else if (line.startsWith("data:")) {
                      if (!data.isEmpty()) {
                        data.append('\n');
                      }
                      data.append(line.substring("data:".length()).trim());
                    }
                  }
                } catch (IOException ignored) {
                }
              },
              "sse-test-reader");
      reader.setDaemon(true);
      reader.start();

      SseEvent connectEvent = queue.poll(5, TimeUnit.SECONDS);
      assertNotNull(connectEvent, "Expected PB_CONNECT event");
      assertEquals("PB_CONNECT", connectEvent.event);
      String clientId = MAPPER.readTree(connectEvent.data).path("clientId").asText();
      assertFalse(clientId.isBlank());
      return new SseClient(stream, reader, clientId, queue);
    }

    JsonNode pollData(long timeout, TimeUnit unit) throws Exception {
      SseEvent event = eventQueue.poll(timeout, unit);
      return event == null ? null : MAPPER.readTree(event.data);
    }

    @Override
    public void close() {
      try {
        stream.close();
      } catch (IOException ignored) {
      }
      try {
        reader.join(1000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }

    private record SseEvent(String event, String data) {
    }
  }
}
