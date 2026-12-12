package io.github.jackbaozz.pocketbase.server.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LogQuerySupportTest {
  @Test
  void logCutoffAndSortHandleDifferentFractionalPrecision() {
    Map<String, Object> firstPageHead = Map.of("id", "head", "created", "2026-12-08T15:00:00.123Z");
    Map<String, Object> earlier = Map.of("id", "earlier", "created", "2026-12-08T15:00:00.122999Z");
    Map<String, Object> later = Map.of("id", "later", "created", "2026-12-08T15:00:00.123100Z");
    Map<String, Object> tied = Map.of("id", "tie", "created", "2026-12-08 15:00:00.123000Z");
    var logs = new ArrayList<>(List.of(earlier, firstPageHead, tied, later));

    LogQuerySupport.sort(logs, SearchQuerySupport.parse(Map.of("sort", "-created,-id")).sort());
    assertEquals(List.of(later, tied, firstPageHead, earlier), logs);

    String cutoff = "created <= '2026-12-08T15:00:00.123Z'";
    assertTrue(matches(firstPageHead, cutoff));
    assertTrue(matches(earlier, cutoff));
    assertTrue(matches(tied, cutoff));
    assertFalse(matches(later, cutoff));
    assertEquals("2026-12-08 15:00:00.123000Z", tied.get("created"));
  }

  private boolean matches(Map<String, Object> log, String filter) {
    return RuleEvaluator.matches(
        filter, RuleEvaluator.context(LogQuerySupport.filterRecord(log, filter), null, Map.of(), "GET", null));
  }
}
