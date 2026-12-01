package io.github.jackbaozz.pocketbase.server.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OAuth2RedirectInputTest {
  private final ObjectMapper mapper = new ObjectMapper();

  @Test
  void usesTheFirstQueryValueAndFormBodyTakesPriority() throws Exception {
    assertEquals(Map.of("state", "original", "code", "a+b"),
        OAuth2RedirectInput.query("state=original&state=ignored&code=a%2Bb&ignored=%ZZ"));
    assertEquals(Map.of("state", "original", "key", "from-query"), body(
        "application/x-www-form-urlencoded", "state=original&state=ignored",
        "state=from-query&key=from-query", "state", "key"));
  }

  @Test
  void bindsJsonStringsAndRejectsDuplicateOrNonStringFields() throws Exception {
    assertEquals(Map.of("state", "original", "key", "once"), body(
        "application/json; charset=utf-8", "{\"State\":\"original\",\"key\":\"once\"}", null, "state", "key"));
    assertEquals(Map.of("code", "example"), body(
        "application/json", "{\"code\":\"example\",\"user\":\"ignored\"}", null, "code", "user"));
    assertThrows(IOException.class, () -> body(
        "application/json", "{\"state\":\"one\",\"state\":\"two\"}", null, "state"));
    assertThrows(IOException.class, () -> body("application/json", "{\"key\":false}", null, "key"));
  }

  @Test
  void preservesMultipartAppleUserTextAndSupportsXmlWithoutDocumentTypes() throws Exception {
    String user = "{\"name\": {\"firstName\": \"Ada\"}}";
    assertEquals(Map.of("user", user), body("multipart/form-data; boundary=oauth",
        "--oauth\r\nContent-Disposition: form-data; name=\"user\"\r\n\r\n" + user + "\r\n--oauth--\r\n", null, "user"));
    assertEquals(Map.of("state", "original", "key", "once"), body(
        "application/xml", "<Confirm><State>original</State><Key>once</Key></Confirm>", null, "state", "key"));
    assertThrows(IOException.class, () -> body("application/xml",
        "<!DOCTYPE Confirm><Confirm><State>original</State></Confirm>", null, "state"));
  }

  private Map<String, String> body(String type, String body, String query, String... fields) throws IOException {
    return OAuth2RedirectInput.body(mapper, type, body.getBytes(StandardCharsets.UTF_8), query, fields);
  }
}
