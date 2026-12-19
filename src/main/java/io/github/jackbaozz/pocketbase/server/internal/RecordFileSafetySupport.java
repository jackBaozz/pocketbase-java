package io.github.jackbaozz.pocketbase.server.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.jackbaozz.pocketbase.server.model.CollectionSchema;
import io.github.jackbaozz.pocketbase.server.model.FieldSchema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Shared validation and filesystem containment checks for record IDs and record files. */
public final class RecordFileSafetySupport {
  public static final int DEFAULT_MAX_ID_LENGTH = 255;
  private static final String FORBIDDEN_PK_CHARS = "./\\|\"'`<>:?*%$\0\t\n\r ";
  private static final Set<String> RESERVED_PKS =
      Set.of(
          "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7",
          "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

  private RecordFileSafetySupport() {
  }

  public static String resolveAndValidateNewRecordId(
      ObjectMapper mapper,
      CollectionSchema collection,
      JsonNode body,
      Predicate<String> existsCaseInsensitive,
      Map<String, Object> errors) {
    if (body == null || !body.has("id") || body.get("id").isNull()) {
      return IdGenerator.id();
    }
    JsonNode idNode = body.get("id");
    if (idNode.isTextual() && idNode.asText().isEmpty()) {
      return IdGenerator.id();
    }
    if (!idNode.isTextual()) {
      errors.put("id", ApiErrors.validationError("validation_invalid_value", "Invalid record id."));
      return "";
    }
    String id = idNode.asText();
    FieldSchema idField = RecordFieldResolverSupport.field(collection, "id");
    if (idField != null) {
      FieldValidator.normalizeFieldValue(mapper, idField, idNode, false, errors, (c, t) -> true);
    }
    if (!errors.containsKey("id")) {
      boolean hasExplicitMax =
          idField != null && idField.options != null && idField.options.containsKey("max");
      if (!hasExplicitMax && id.length() > DEFAULT_MAX_ID_LENGTH) {
        errors.put(
            "id",
            ApiErrors.validationError(
                "validation_length_out_of_range",
                "Cannot be more than " + DEFAULT_MAX_ID_LENGTH + " characters."));
      } else if (hasForbiddenPkChar(id)) {
        errors.put(
            "id",
            ApiErrors.validationError(
                "validation_forbidden_pk_character", "Invalid primary key character."));
      } else if (isReservedPk(id)) {
        errors.put(
            "id",
            ApiErrors.validationError(
                "validation_reserved_pk", "The primary key is reserved and cannot be used."));
      } else if (existsCaseInsensitive != null && existsCaseInsensitive.test(id)) {
        errors.put(
            "id",
            ApiErrors.validationError(
                "validation_not_unique", ApiErrors.MESSAGE_VALUE_MUST_BE_UNIQUE));
      }
    }
    return id;
  }

  public static boolean isValidRecordIdForPath(String recordId) {
    return recordId != null
        && !recordId.isEmpty()
        && recordId.length() <= DEFAULT_MAX_ID_LENGTH
        && !hasForbiddenPkChar(recordId)
        && !isReservedPk(recordId);
  }

  public static void requireValidRecordIdForFileOps(String recordId) {
    if (!isValidRecordIdForPath(recordId)) {
      throw new ApiException(
          400,
          "Failed to process record files.",
          ApiErrors.fieldError("id", "validation_invalid_format", "Invalid record id."));
    }
  }

  public static boolean isPlainFilename(String name) {
    return name != null
        && !name.isBlank()
        && !".".equals(name)
        && !"..".equals(name)
        && name.indexOf('/') < 0
        && name.indexOf('\\') < 0
        && name.indexOf('\0') < 0;
  }

  public static Path resolveRecordDir(Path storageDir, String collectionId, String recordId) {
    requireValidRecordIdForFileOps(recordId);
    if (!isPlainFilename(collectionId)) {
      throw invalidUploadFilename();
    }
    Path root = storageDir.toAbsolutePath().normalize();
    Path collectionDir = root.resolve(collectionId).normalize();
    Path recordDir = collectionDir.resolve(recordId).normalize();
    if (collectionDir.getParent() == null
        || !collectionDir.getParent().equals(root)
        || recordDir.getParent() == null
        || !recordDir.getParent().equals(collectionDir)
        || Files.isSymbolicLink(root)
        || Files.isSymbolicLink(collectionDir)
        || Files.isSymbolicLink(recordDir)) {
      throw invalidUploadFilename();
    }
    return recordDir;
  }

  public static Path resolveRecordDirOrNull(Path storageDir, String collectionId, String recordId) {
    if (!isValidRecordIdForPath(recordId) || !isPlainFilename(collectionId)) {
      return null;
    }
    Path root = storageDir.toAbsolutePath().normalize();
    Path collectionDir = root.resolve(collectionId).normalize();
    Path recordDir = collectionDir.resolve(recordId).normalize();
    if (collectionDir.getParent() == null
        || !collectionDir.getParent().equals(root)
        || recordDir.getParent() == null
        || !recordDir.getParent().equals(collectionDir)
        || Files.isSymbolicLink(root)
        || Files.isSymbolicLink(collectionDir)
        || Files.isSymbolicLink(recordDir)) {
      return null;
    }
    return recordDir;
  }

  public static Path resolveFileInRecordDir(Path recordDir, String filename) {
    if (!isPlainFilename(filename)) {
      throw invalidUploadFilename();
    }
    Path target = recordDir.resolve(filename).normalize();
    if (target.getParent() == null
        || !target.getParent().equals(recordDir)
        || Files.isSymbolicLink(target)) {
      throw invalidUploadFilename();
    }
    return target;
  }

  public static boolean isEmptyDirectory(Path dir) {
    if (dir == null || !Files.exists(dir) || !Files.isDirectory(dir) || Files.isSymbolicLink(dir)) {
      return false;
    }
    try (var stream = Files.list(dir)) {
      return stream.findAny().isEmpty();
    } catch (IOException e) {
      return false;
    }
  }

  public static void cleanupEmptyNewRecordDir(
      Path storageDir,
      String collectionId,
      String recordId,
      Predicate<String> existsCaseInsensitive) {
    if (!isValidRecordIdForPath(recordId)) {
      return;
    }
    if (existsCaseInsensitive != null && existsCaseInsensitive.test(recordId)) {
      return;
    }
    Path recordDir = resolveRecordDirOrNull(storageDir, collectionId, recordId);
    if (recordDir != null && isEmptyDirectory(recordDir)) {
      try {
        Files.deleteIfExists(recordDir);
      } catch (IOException ignored) {
      }
    }
  }

  public static void deleteRemovedFileAndThumbs(Path recordDir, String filename)
      throws IOException {
    if (!isPlainFilename(filename)) {
      return;
    }
    Path target = recordDir.resolve(filename).normalize();
    if (target.getParent() == null
        || !target.getParent().equals(recordDir)
        || Files.isSymbolicLink(target)) {
      return;
    }
    Files.deleteIfExists(target);

    String safeName = filename.replaceAll("[^A-Za-z0-9._-]", "_");
    Path thumbsDir = recordDir.resolve("thumbs_" + safeName).normalize();
    if (thumbsDir.getParent() != null
        && thumbsDir.getParent().equals(recordDir)
        && Files.isDirectory(thumbsDir)
        && !Files.isSymbolicLink(thumbsDir)) {
      try (var stream = Files.list(thumbsDir)) {
        for (Path entry : stream.toList()) {
          if (Files.isRegularFile(entry) && !Files.isSymbolicLink(entry)) {
            Files.deleteIfExists(entry);
          }
        }
      }
      if (isEmptyDirectory(thumbsDir)) {
        Files.deleteIfExists(thumbsDir);
      }
    }
  }

  private static boolean hasForbiddenPkChar(String value) {
    for (int i = 0; i < value.length(); i++) {
      char ch = value.charAt(i);
      if (ch <= 0x1F || ch == 0x7F || FORBIDDEN_PK_CHARS.indexOf(ch) >= 0) {
        return true;
      }
    }
    return false;
  }

  private static boolean isReservedPk(String value) {
    return value.length() <= 4 && RESERVED_PKS.contains(value.toUpperCase(Locale.ROOT));
  }

  private static ApiException invalidUploadFilename() {
    return new ApiException(
        400,
        "Invalid upload filename.",
        ApiErrors.invalidField("file", "Invalid upload filename."));
  }
}
