package io.github.jackbaozz.pocketbase.server.internal;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.jackbaozz.pocketbase.server.model.CollectionSchema;
import io.github.jackbaozz.pocketbase.server.model.FieldSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Applies PocketBase OAuth2 known-field mappings when creating auth records. */
public final class OAuth2FieldMappingSupport {
  private OAuth2FieldMappingSupport() {
  }

  public static void normalize(CollectionSchema collection) {
    if (collection == null || collection.oauth2 == null) {
      return;
    }
    if (collection.oauth2.mappedFields == null) {
      collection.oauth2.mappedFields = new CollectionSchema.OAuth2MappedFields();
    }
    CollectionSchema.OAuth2MappedFields mapped = collection.oauth2.mappedFields;
    mapped.id = existingFieldOrEmpty(collection, mapped.id);
    mapped.name = existingFieldOrEmpty(collection, mapped.name);
    mapped.username = existingFieldOrEmpty(collection, mapped.username);
    mapped.avatarURL = existingFieldOrEmpty(collection, mapped.avatarURL);
  }

  public static Map<String, List<UploadedFile>> apply(
      CollectionSchema collection,
      ObjectNode payload,
      OAuth2Support.OAuth2User user,
      BiPredicate<String, String> canAssignUsername) {
    Map<String, List<UploadedFile>> files = new LinkedHashMap<>();
    if (collection == null || payload == null || user == null || collection.oauth2 == null) {
      return files;
    }
    normalize(collection);
    CollectionSchema.OAuth2MappedFields mapped = collection.oauth2.mappedFields;
    putIfMissing(payload, mapped.id, user.providerId());
    putIfMissing(payload, mapped.name, user.name());
    if (!isBlank(mapped.username) && !payload.has(mapped.username)) {
      FieldSchema field = field(collection, mapped.username);
      String username = isBlank(user.username()) ? Inflector.slugify(user.name(), "") : user.username();
      if (canAssign(field, username, canAssignUsername)) {
        payload.put(mapped.username, username);
      } else if ("text".equals(field.type)) {
        // Support the common PocketBase user[0-9]{6} template without executing arbitrary generators.
        String template = field.autogeneratePattern != null ? field.autogeneratePattern
            : option(field, "autogeneratePattern", "");
        Matcher generator = Pattern.compile("([a-zA-Z0-9_-]*)\\[0-9\\]\\{([1-9][0-9]?)\\}").matcher(template);
        if (generator.matches()) {
          for (int i = 0; i < 5; i++) {
            String fallback = generator.group(1) + IdGenerator.digits(Integer.parseInt(generator.group(2)));
            if (canAssign(field, fallback, canAssignUsername)) {
              payload.put(mapped.username, fallback);
              break;
            }
          }
        }
      }
    }
    if (!isBlank(mapped.avatarURL)
        && !payload.has(mapped.avatarURL)
        && !isBlank(user.avatarURL())) {
      FieldSchema field = field(collection, mapped.avatarURL);
      if (field != null && "file".equals(field.type)) {
        long maxSize = field.maxSize == null || field.maxSize <= 0 ? 5L << 20 : field.maxSize;
        OAuth2Support.downloadFile(user.avatarURL(), maxSize)
            .ifPresent(
                download -> files.put(
                    mapped.avatarURL,
                    List.of(
                        new UploadedFile(
                            mapped.avatarURL,
                            download.filename(),
                            download.contentType(),
                            download.bytes()))));
      } else {
        payload.put(mapped.avatarURL, user.avatarURL());
      }
    }
    return files;
  }

  public static boolean usernameAvailable(CollectionSchema collection, String name, BooleanSupplier unused) {
    FieldSchema schema = field(collection, name);
    return !schema.unique && collection.indexes.stream()
        .noneMatch(index -> CollectionIndexSupport.isSingleColumnUnique(index, name)) || unused.getAsBoolean();
  }

  private static String option(FieldSchema field, String key, String fallback) {
    return field.options == null || field.options.get(key) == null
        ? fallback : field.options.get(key).asText(fallback);
  }

  private static boolean canAssign(FieldSchema field, String value, BiPredicate<String, String> available) {
    if (isBlank(value)) {
      return false;
    }
    if ("text".equals(field.type)) {
      try {
        int min = field.min == null ? Integer.parseInt(option(field, "min", "0")) : field.min.asInt();
        int max = field.max == null ? Integer.parseInt(option(field, "max", "0")) : field.max.asInt();
        String pattern = field.pattern == null ? option(field, "pattern", "") : field.pattern;
        int length = value.codePointCount(0, value.length());
        if (length < min || length > (max > 0 ? max : 5000)
            || !pattern.isEmpty() && !Pattern.compile(pattern).matcher(value).find()) {
          return false;
        }
      } catch (IllegalArgumentException invalidOption) {
        return false;
      }
    }
    return available == null || available.test(field.name, value);
  }

  private static void putIfMissing(ObjectNode payload, String field, String value) {
    if (!isBlank(field) && !payload.has(field) && !isBlank(value)) {
      payload.put(field, value);
    }
  }

  private static String existingFieldOrEmpty(CollectionSchema collection, String name) {
    return isBlank(name) || field(collection, name) == null ? "" : name.trim();
  }

  private static FieldSchema field(CollectionSchema collection, String name) {
    if (collection.fields == null || isBlank(name)) {
      return null;
    }
    return collection.fields.stream()
        .filter(candidate -> candidate != null && name.equals(candidate.name))
        .findFirst()
        .orElse(null);
  }

  private static boolean isBlank(String value) {
    return value == null || value.trim().isBlank();
  }
}
