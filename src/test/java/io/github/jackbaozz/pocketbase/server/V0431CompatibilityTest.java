package io.github.jackbaozz.pocketbase.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class V0431CompatibilityTest {
  private static final String PASSWORD = "Fixture_password_741";
  private static final String READER = "reader@example.test";

  @TempDir
  Path dataDir;
  private LocalPocketBase server;
  private final HttpClient client = HttpClient.newHttpClient();
  private final ObjectMapper mapper = new ObjectMapper();
  private String admin;

  @BeforeEach
  void start() throws Exception {
    server = TestDatabaseFactory.start(new ServerConfig("127.0.0.1", 0, dataDir, null, null, null));
    request("POST", "/api/bootstrap/superuser", null,
        Map.of("email", "admin@example.test", "password", PASSWORD));
    admin = login("_superusers", "admin@example.test", "").path("token").asText();
  }

  @AfterEach
  void close() {
    if (server != null) {
      server.close();
    }
  }

  @Test
  void checksVisibilityForEachForwardExpandSegment() throws Exception {
    String teams = createCollection("expand_teams", "published = true", List.of(
        Map.of("name", "label", "type", "text"), Map.of("name", "published", "type", "bool")));
    String publicTeam = id(createRecord("expand_teams", Map.of("label", "Public", "published", true)));
    String otherTeam = id(createRecord("expand_teams", Map.of("label", "Other", "published", true)));
    String restrictedTeam = id(createRecord("expand_teams", Map.of("label", "Restricted", "published", false)));
    String projects = createCollection("expand_projects", "", List.of(
        relation("team", teams, false, 1), relation("internalTeam", teams, true, 1),
        relation("restrictedTeam", teams, false, 1)));
    String project = id(createRecord("expand_projects",
        Map.of("team", publicTeam, "internalTeam", otherTeam, "restrictedTeam", restrictedTeam)));
    createCollection("expand_reports", "", List.of(relation("project", projects, false, 1)));
    String report = id(createRecord("expand_reports", Map.of("project", project)));

    request("POST", "/api/collections", admin, Map.of("name", "expand_readers", "type", "auth",
        "fields", List.of(relation("internalTeam", teams, true, 1))));
    createRecord("expand_readers", Map.of("email", READER, "password", PASSWORD,
        "passwordConfirm", PASSWORD, "internalTeam", otherTeam));
    JsonNode login = login("expand_readers", READER, "?expand=internalTeam");
    assertFalse(login.path("record").path("expand").has("internalTeam"));

    String query = "?expand=team,internalTeam,restrictedTeam";
    String projectPath = "/api/collections/expand_projects/records/" + project;
    for (String viewer : new String[] {null, login.path("token").asText()}) {
      JsonNode json = request("GET", projectPath + query, viewer, null);
      assertFalse(json.has("internalTeam"));
      assertEquals(publicTeam, id(json.path("expand").path("team")));
      assertFalse(json.path("expand").has("internalTeam"));
      assertFalse(json.path("expand").has("restrictedTeam"));
    }
    JsonNode adminExpand = request("GET", projectPath + query, admin, null).path("expand");
    assertEquals(otherTeam, id(adminExpand.path("internalTeam")));
    assertEquals(restrictedTeam, id(adminExpand.path("restrictedTeam")));

    String reportPath = "/api/collections/expand_reports/records/" + report;
    JsonNode nested = request("GET", reportPath + "?expand=project.team,project.internalTeam", null, null)
        .path("expand").path("project").path("expand");
    assertEquals(publicTeam, id(nested.path("team")));
    assertFalse(nested.has("internalTeam"));
    assertFalse(request("GET", reportPath + "?expand=project.internalTeam", null, null).has("expand"));

    JsonNode page = request("GET", "/api/collections/expand_projects/records" + query, null, null);
    assertEquals(1, page.path("items").size());
    assertEquals(publicTeam, id(page.path("items").get(0).path("expand").path("team")));
    assertFalse(page.path("items").get(0).path("expand").has("internalTeam"));
  }

  @Test
  void reverseExpandUsesSourceFieldVisibilityAndRelatedViewRule() throws Exception {
    String tags = createCollection("expand_tags", "", List.of(Map.of("name", "label", "type", "text")));
    String tag = id(createRecord("expand_tags", Map.of("label", "Example")));
    String other = id(createRecord("expand_tags", Map.of("label", "Other")));
    createCollection("expand_links", "published = true", List.of(
        Map.of("name", "published", "type", "bool"),
        relation("tags", tags, false, 3), relation("primaryTag", tags, true, 1)));
    String shown = id(createRecord("expand_links",
        Map.of("published", true, "tags", List.of(other, tag), "primaryTag", tag)));
    createRecord("expand_links", Map.of("published", false, "tags", List.of(tag)));
    createRecord("expand_links", Map.of("published", true, "tags", List.of(other), "primaryTag", other));

    request("POST", "/api/collections", admin, Map.of("name", "expand_details", "viewRule", "",
        "fields", List.of(relation("tag", tags, false, 1)),
        "indexes", List.of("CREATE UNIQUE INDEX idx_expand_detail_tag ON expand_details (tag)")));
    String detail = id(createRecord("expand_details", Map.of("tag", tag)));

    String backPath = "/api/collections/expand_tags/records/" + tag
        + "?expand=expand_links_via_tags,expand_links_via_primaryTag,expand_details_via_tag";
    JsonNode publicExpand = request("GET", backPath, null, null).path("expand");
    assertTrue(publicExpand.path("expand_links_via_tags").isArray());
    assertEquals(1, publicExpand.path("expand_links_via_tags").size());
    assertEquals(shown, id(publicExpand.path("expand_links_via_tags").get(0)));
    assertFalse(publicExpand.has("expand_links_via_primaryTag"));
    assertTrue(publicExpand.path("expand_details_via_tag").isObject());
    assertEquals(detail, id(publicExpand.path("expand_details_via_tag")));

    JsonNode adminExpand = request("GET", backPath, admin, null).path("expand");
    assertEquals(2, adminExpand.path("expand_links_via_tags").size());
    assertEquals(1, adminExpand.path("expand_links_via_primaryTag").size());
    assertEquals(shown, id(adminExpand.path("expand_links_via_primaryTag").get(0)));

    createCollection("expand_legacy", "", List.of(relation("tag_ref", tags, false, 1)));
    String legacyRecord = id(createRecord("expand_legacy", Map.of("tag_ref", tag)));
    String legacyExpand = "expand_legacy(tag_ref)";
    JsonNode legacy = request("GET", "/api/collections/expand_tags/records/" + tag + "?expand=" + legacyExpand,
        null, null).path("expand").path(legacyExpand);
    assertEquals(1, legacy.size());
    assertEquals(legacyRecord, id(legacy.get(0)));
  }

  private static Map<String, Object> relation(String name, String collection, boolean hidden, int maxSelect) {
    return Map.of("name", name, "type", "relation", "collectionId", collection, "hidden", hidden,
        "maxSelect", maxSelect);
  }

  private String createCollection(String name, String viewRule, List<?> fields) throws Exception {
    return id(request("POST", "/api/collections", admin,
        Map.of("name", name, "listRule", "", "viewRule", viewRule, "fields", fields)));
  }

  private JsonNode createRecord(String collection, Map<String, Object> values) throws Exception {
    return request("POST", "/api/collections/" + collection + "/records", admin, values);
  }

  private JsonNode login(String collection, String email, String query) throws Exception {
    return request("POST", "/api/collections/" + collection + "/auth-with-password" + query,
        null, Map.of("identity", email, "password", PASSWORD));
  }

  private static String id(JsonNode record) {
    return record.path("id").asText();
  }

  private JsonNode request(String method, String path, String token, Object body) throws Exception {
    var builder = HttpRequest.newBuilder(URI.create(server.baseUrl() + path)).timeout(Duration.ofSeconds(10));
    if (token != null) {
      builder.header("Authorization", token);
    }
    if (body != null) {
      builder.header("Content-Type", "application/json");
    }
    builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
        : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
    var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), () -> method + " " + path + ": " + response.body());
    return mapper.readTree(response.body());
  }
}
