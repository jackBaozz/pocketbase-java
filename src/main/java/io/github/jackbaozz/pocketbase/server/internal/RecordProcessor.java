package io.github.jackbaozz.pocketbase.server.internal;

import io.github.jackbaozz.pocketbase.server.model.CollectionSchema;
import io.github.jackbaozz.pocketbase.server.model.FieldSchema;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RecordProcessor {
  private static final int MAX_EXPAND_DEPTH = 6;
  private static final int MAX_BACK_RELATION_RECORDS = 1000;
  private static final Pattern LEGACY_BACK_RELATION = Pattern.compile("^(\\w+)\\((\\w+)\\)$");

  private RecordProcessor() {
  }

  public interface StoreContext {
    CollectionSchema getCollection(String nameOrId);

    Map<String, Object> getRecord(CollectionSchema collection, String id);

    default List<Map<String, Object>> getRecordsReferencing(
        CollectionSchema collection, FieldSchema field, String id, int limit) {
      return recordsForRule(collection.name).stream()
          .filter(record -> RecordFieldResolverSupport.relationIds(record.get(field.name)).contains(id))
          .limit(limit)
          .toList();
    }

    Map<String, Object> findRecordByEmail(CollectionSchema collection, String email);

    void updateRecordField(
        CollectionSchema collection, String recordId, Map<String, Object> fields);

    boolean canView(
        CollectionSchema collection,
        Map<String, Object> record,
        Map<String, String> query,
        RequestPrincipal principal);

    default boolean canView(
        CollectionSchema collection,
        Map<String, Object> record,
        RuleRequestContext request,
        RequestPrincipal principal) {
      RuleRequestContext safeRequest = request == null ? RuleRequestContext.empty() : request;
      return canView(collection, record, safeRequest.query(), principal);
    }

    default List<Map<String, Object>> recordsForRule(String collectionName) {
      return List.of();
    }
  }

  public static Map<String, Object> process(
      StoreContext ctx,
      CollectionSchema collection,
      Map<String, Object> record,
      boolean includeHidden,
      Map<String, String> query,
      RequestPrincipal principal) {
    return process(
        ctx, collection, record, includeHidden, RuleRequestContext.of(query, Map.of()), principal);
  }

  public static Map<String, Object> process(
      StoreContext ctx,
      CollectionSchema collection,
      Map<String, Object> record,
      boolean includeHidden,
      RuleRequestContext request,
      RequestPrincipal principal) {
    Map<String, Object> out = publicRecord(collection, record, includeHidden);
    RuleRequestContext safeRequest = request == null ? RuleRequestContext.empty() : request;
    Map<String, String> safeQuery = safeRequest.query();
    applyAuthVisibility(ctx, collection, record, out, safeRequest, principal, includeHidden);
    applyExpand(
        ctx,
        collection,
        record,
        out,
        expandPaths(safeQuery.get("expand")),
        safeRequest,
        principal,
        includeHidden,
        0);
    return selectFields(out, safeQuery.get("fields"));
  }

  /** Only decorate the update snapshot, never the stored record. */
  public static Map<String, Object> updateSnapshot(
      CollectionSchema collection, Object originalKey, Map<String, Object> record) {
    if (record == null || !"auth".equals(collection.type)
        || !(originalKey instanceof String key) || key.isEmpty()
        || Objects.equals(key, record.get("tokenKey"))) {
      return record;
    }
    Map<String, Object> snapshot = new LinkedHashMap<>(record);
    snapshot.put("tokenKeyChanged", true);
    return snapshot;
  }

  public static Map<String, Object> publicRecord(
      CollectionSchema collection, Map<String, Object> record, boolean includeHidden) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("id", record.get("id"));
    out.put("collectionId", collection.id);
    out.put("collectionName", collection.name);
    out.put("created", record.get("created"));
    out.put("updated", record.get("updated"));
    if ("auth".equals(collection.type) && Boolean.TRUE.equals(record.get("tokenKeyChanged"))) {
      out.put("tokenKeyChanged", true);
    }
    for (FieldSchema field : collection.fields) {
      if ("password".equalsIgnoreCase(field.type))
        continue;
      if ("tokenKey".equals(field.name))
        continue;
      if (field.hidden && !includeHidden)
        continue;
      if (record.containsKey(field.name)) {
        out.put(field.name, record.get(field.name));
      }
    }
    return out;
  }

  private static boolean applyExpand(
      StoreContext ctx,
      CollectionSchema collection,
      Map<String, Object> source,
      Map<String, Object> output,
      List<List<String>> paths,
      RuleRequestContext request,
      RequestPrincipal principal,
      boolean includeHidden,
      int depth) {
    if (paths.isEmpty() || depth >= MAX_EXPAND_DEPTH)
      return true;

    Map<String, List<List<String>>> grouped = new LinkedHashMap<>();
    for (List<String> path : paths) {
      List<List<String>> nested = grouped.computeIfAbsent(path.get(0), ignored -> new ArrayList<>());
      if (path.size() > 1) {
        nested.add(path.subList(1, path.size()));
      }
    }

    boolean superuser = principal != null && principal.superuser();
    boolean applied = false;
    Map<String, Object> expanded = new LinkedHashMap<>();
    RuleRequestContext expandRequest = request.withContext(RuleRequestContext.EXPAND);
    for (Map.Entry<String, List<List<String>>> entry : grouped.entrySet()) {
      ExpandRelation relation = expandRelation(ctx, collection, entry.getKey());
      // Hidden links must not be followed, even if both records are otherwise visible.
      // For a back relation, the visibility is that of its original source field.
      if (relation == null
          || (!superuser && (relation.field().hidden || relation.target().viewRule == null))) {
        continue;
      }

      CollectionSchema target = relation.target();
      boolean includeRelatedHidden = includeHidden || superuser;
      boolean hasViewableRecords = false;
      List<Map<String, Object>> related = new ArrayList<>();
      for (Map<String, Object> relatedRecord : relatedRecords(ctx, source, relation)) {
        if (!ctx.canView(target, relatedRecord, expandRequest, principal))
          continue;
        hasViewableRecords = true;
        Map<String, Object> relatedOutput = publicRecord(target, relatedRecord, includeRelatedHidden);
        applyAuthVisibility(
            ctx, target, relatedRecord, relatedOutput, expandRequest, principal, includeRelatedHidden);
        if (applyExpand(
            ctx,
            target,
            relatedRecord,
            relatedOutput,
            entry.getValue(),
            expandRequest,
            principal,
            includeRelatedHidden,
            depth + 1)) {
          related.add(relatedOutput);
        }
      }

      // A denied nested path doesn't add its parent on its own. Other valid paths still expand.
      applied |= !hasViewableRecords || !related.isEmpty();
      if (!related.isEmpty()) {
        expanded.put(entry.getKey(), relation.multiple() ? related : related.get(0));
      }
    }

    if (applied) {
      output.put("expand", expanded);
    }
    return applied;
  }

  private static ExpandRelation expandRelation(
      StoreContext ctx, CollectionSchema collection, String name) {
    Matcher legacy = LEGACY_BACK_RELATION.matcher(name);
    var back = legacy.matches()
        ? RecordFieldResolverSupport.backRelation(ctx::getCollection, collection, legacy.group(1), legacy.group(2))
        : RecordFieldResolverSupport.backRelation(ctx, collection, name);
    if (back != null) {
      boolean single = back.collection().indexes != null && back.collection().indexes.stream()
          .anyMatch(index -> CollectionIndexSupport.isSingleColumnUnique(index, back.field().name));
      return new ExpandRelation(back.collection(), back.field(), true, !single);
    }

    FieldSchema field = relationField(collection, name);
    CollectionSchema target = field == null ? null : RecordFieldResolverSupport.relationCollection(ctx, field);
    return target == null ? null
        : new ExpandRelation(target, field, false, RecordFieldResolverSupport.isMultiple(field));
  }

  private static List<Map<String, Object>> relatedRecords(
      StoreContext ctx, Map<String, Object> source, ExpandRelation relation) {
    if (relation.reverse()) {
      return source.get("id") instanceof String id && !id.isEmpty()
          ? ctx.getRecordsReferencing(relation.target(), relation.field(), id, MAX_BACK_RELATION_RECORDS)
          : List.of();
    }
    return RecordFieldResolverSupport.relationIds(source.get(relation.field().name)).stream()
        .distinct()
        .map(id -> ctx.getRecord(relation.target(), id))
        .filter(Objects::nonNull)
        .toList();
  }

  private record ExpandRelation(
      CollectionSchema target, FieldSchema field, boolean reverse, boolean multiple) {
  }

  private static void applyAuthVisibility(
      StoreContext ctx,
      CollectionSchema collection,
      Map<String, Object> record,
      Map<String, Object> output,
      RuleRequestContext request,
      RequestPrincipal principal,
      boolean includeHidden) {
    if (!"auth".equals(collection.type) || !output.containsKey("email")) {
      return;
    }
    boolean owner =
        principal != null
            && String.valueOf(record.get("id")).equals(principal.id())
            && (collection.id.equals(principal.collectionId())
                || collection.name.equals(principal.collectionName()));
    if (includeHidden || owner || truthy(record.get("emailVisibility"))) {
      return;
    }
    boolean manager =
        AuthRecordMutationSupport.hasManageAccess(
            collection, record, Map.of(), request, "GET", principal, ctx);
    if (!manager) {
      output.remove("email");
    }
  }

  private static boolean truthy(Object value) {
    if (value instanceof Boolean bool)
      return bool;
    if (value instanceof Number number)
      return number.intValue() != 0;
    return value != null && Boolean.parseBoolean(String.valueOf(value));
  }

  private static FieldSchema relationField(CollectionSchema collection, String name) {
    for (FieldSchema field : collection.fields) {
      if (field.name.equals(name) && "relation".equalsIgnoreCase(field.type)) {
        return field;
      }
    }
    return null;
  }

  private static List<List<String>> expandPaths(String expandParam) {
    if (expandParam == null || expandParam.isBlank())
      return List.of();
    return Arrays.stream(expandParam.split(","))
        .map(path -> path.trim().replace(" ", "").replaceAll("^\\.+|\\.+$", ""))
        .filter(s -> !s.isEmpty())
        .map(s -> Arrays.asList(s.split("\\.")))
        .toList();
  }

  public static Map<String, Object> selectFields(Map<String, Object> source, String fields) {
    if (fields == null || fields.isBlank() || "*".equals(fields.trim()))
      return source;

    List<List<String>> paths =
        Arrays.stream(fields.split(","))
            .map(String::trim)
            .filter(s -> !s.isEmpty() && !s.equals("*"))
            .map(s -> Arrays.asList(s.split("\\.")))
            .toList();

    if (paths.isEmpty())
      return source;

    Map<String, Object> out = new LinkedHashMap<>();
    for (List<String> path : paths) {
      copySelectedField(source, out, path, 0);
    }
    return out;
  }

  private static void copySelectedField(
      Object source, Object target, List<String> path, int index) {
    if (index >= path.size() || source == null || target == null)
      return;
    String key = path.get(index);
    boolean isLast = index == path.size() - 1;

    if (source instanceof Map<?, ?> sourceMap && target instanceof Map<?, ?> targetMap) {
      if ("*".equals(key)) {
        if (isLast) {
          Map<String, Object> typedTarget = Unsafe.stringObjectMap(targetMap);
          sourceMap.forEach(
              (sourceKey, value) -> typedTarget.put(String.valueOf(sourceKey), value));
        }
        return;
      }
      if (!sourceMap.containsKey(key))
        return;
      Object sourceVal = sourceMap.get(key);

      if (isLast) {
        Map<String, Object> typedTarget = Unsafe.stringObjectMap(targetMap);
        typedTarget.put(key, sourceVal);
        return;
      }

      if (sourceVal instanceof Map<?, ?> valMap) {
        Map<String, Object> typedTarget = Unsafe.stringObjectMap(targetMap);
        Map<String, Object> nextTarget =
            Unsafe.stringObjectMap(typedTarget.computeIfAbsent(key, k -> new LinkedHashMap<>()));
        copySelectedField(valMap, nextTarget, path, index + 1);
      } else if (sourceVal instanceof List<?> valList) {
        Map<String, Object> typedTarget = Unsafe.stringObjectMap(targetMap);
        List<Object> nextTargetList =
            Unsafe.objectList(typedTarget.computeIfAbsent(key, k -> new ArrayList<>()));
        for (int i = 0; i < valList.size(); i++) {
          if (i >= nextTargetList.size())
            nextTargetList.add(new LinkedHashMap<>());
          copySelectedField(valList.get(i), nextTargetList.get(i), path, index + 1);
        }
      }
    }
  }
}
