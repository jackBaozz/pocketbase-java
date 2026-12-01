package io.github.jackbaozz.pocketbase.server.internal;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

/** PocketBase's body binding for the OAuth2 redirect and confirmation requests. */
final class OAuth2RedirectInput {
  private OAuth2RedirectInput() {
  }

  static Map<String, String> query(String rawQuery) {
    return parameters(rawQuery, false);
  }

  static Map<String, String> body(
      ObjectMapper mapper, String contentType, byte[] bytes, String rawQuery, String... fields)
      throws IOException {
    if (bytes.length == 0) {
      return Map.of();
    }
    String type = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    if ("application/x-www-form-urlencoded".equals(type)) {
      Map<String, String> values = parameters(new String(bytes, StandardCharsets.UTF_8), true);
      parameters(rawQuery, true).forEach(values::putIfAbsent);
      return values;
    }
    if ("multipart/form-data".equals(type)) {
      Map<String, String> values = parameters(rawQuery, true);
      MultipartFormData.parseTextFields(contentType, bytes, mapper).fields().fields()
          .forEachRemaining(entry -> values.putIfAbsent(entry.getKey(), entry.getValue().asText()));
      return values;
    }
    Set<String> allowedFields = Set.of(fields);
    if ("application/json".equals(type)) {
      JsonNode data = mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(bytes);
      if (data != null && data.isNull()) {
        return Map.of();
      }
      if (data == null || !data.isObject()) {
        throw new IOException("Expected an OAuth2 JSON object.");
      }
      Map<String, String> values = new LinkedHashMap<>();
      var entries = data.fields();
      while (entries.hasNext()) {
        var entry = entries.next();
        String name = entry.getKey().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        // Apple sends its user profile through form_post; upstream excludes it from JSON binding.
        if (!"user".equals(name) && allowedFields.contains(name) && !entry.getValue().isNull()) {
          if (!entry.getValue().isTextual() || values.putIfAbsent(name, entry.getValue().asText()) != null) {
            throw new IOException("Invalid OAuth2 JSON field.");
          }
        }
      }
      return values;
    }
    if ("text/xml".equals(type) || "application/xml".equals(type)) {
      return xml(bytes, allowedFields);
    }
    throw new IOException("Unsupported OAuth2 request content type.");
  }

  private static Map<String, String> parameters(String raw, boolean strict) {
    Map<String, String> values = new LinkedHashMap<>();
    if (raw == null || raw.isEmpty()) {
      return values;
    }
    for (String pair : raw.split("&")) {
      if (pair.isEmpty()) {
        continue;
      }
      try {
        if (pair.indexOf(';') >= 0) {
          throw new IllegalArgumentException("Invalid OAuth2 form parameter.");
        }
        int split = pair.indexOf('=');
        String name = split < 0 ? pair : pair.substring(0, split);
        String value = split < 0 ? "" : pair.substring(split + 1);
        values.putIfAbsent(URLDecoder.decode(name, StandardCharsets.UTF_8),
            URLDecoder.decode(value, StandardCharsets.UTF_8));
      } catch (IllegalArgumentException e) {
        if (strict) {
          throw e;
        }
      }
    }
    return values;
  }

  private static Map<String, String> xml(byte[] bytes, Set<String> fields) throws IOException {
    // Never resolve entities or load external data on this unauthenticated endpoint.
    XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    Map<String, String> values = new LinkedHashMap<>();
    try {
      var reader = factory.createXMLStreamReader(new ByteArrayInputStream(bytes));
      try {
        int depth = 0;
        while (reader.hasNext()) {
          int event = reader.next();
          if (event == XMLStreamConstants.DTD || event == XMLStreamConstants.ENTITY_REFERENCE) {
            throw new IOException("Unsupported OAuth2 XML document.");
          }
          if (event == XMLStreamConstants.START_ELEMENT) {
            if (++depth == 2) {
              String field = switch (reader.getLocalName()) {
                case "State" -> "state";
                case "Code" -> "code";
                case "Error" -> "error";
                case "AppleUser" -> "user";
                case "Key" -> "key";
                default -> "";
              };
              if (fields.contains(field)) {
                values.put(field, reader.getElementText());
                depth--;
              }
            }
          } else if (event == XMLStreamConstants.END_ELEMENT && --depth == 0) {
            return values;
          }
        }
        return values;
      } finally {
        reader.close();
      }
    } catch (XMLStreamException e) {
      throw new IOException("Invalid OAuth2 XML document.", e);
    }
  }
}
