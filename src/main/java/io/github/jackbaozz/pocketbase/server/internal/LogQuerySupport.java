package io.github.jackbaozz.pocketbase.server.internal;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Chronological log comparisons without changing the timestamps returned by the API. */
public final class LogQuerySupport {
  private static final DateTimeFormatter SORT_TIMESTAMP =
      new DateTimeFormatterBuilder().appendInstant(9).toFormatter();

  private LogQuerySupport() {
  }

  public static Map<String, Object> filterRecord(Map<String, Object> log, String filter) {
    if (filter.contains("created") && log.get("created") instanceof String raw) {
      Instant created = RuleEvaluator.parseTimestamp(raw);
      if (created != null) {
        Map<String, Object> typed = new LinkedHashMap<>(log);
        typed.put("created", new RuleEvaluator.Timestamp(raw, created));
        return typed;
      }
    }
    return log;
  }

  public static void sort(
      List<Map<String, Object>> logs, List<SearchQuerySupport.SortTerm> requested) {
    Map<String, String> sortTimestamps = new HashMap<>();
    SearchQuerySupport.sortMaps(logs, requested, "-created", (log, field) -> {
      if ("created".equals(field) && log.get(field) instanceof String raw) {
        return sortTimestamps.computeIfAbsent(raw, value -> {
          Instant created = RuleEvaluator.parseTimestamp(value);
          return created == null ? value : SORT_TIMESTAMP.format(created);
        });
      }
      return SearchQuerySupport.readPath(log, field);
    });
  }
}
