import { describe, expect, it } from "vitest";
import { logChartAxisWidth } from "./logChartLayout";

describe("logs chart axis", () => {
  it("matches upstream width tiers for the largest bucket", () => {
    expect(logChartAxisWidth([], 0)).toBe(55);
    expect(logChartAxisWidth([], 9_999)).toBe(55);
    expect(logChartAxisWidth([], 10_000)).toBe(65);
    expect(logChartAxisWidth(["10,000"], 10_000)).toBe(65);
    expect(logChartAxisWidth([], 100_000)).toBe(65);
    expect(logChartAxisWidth([], 100_001)).toBe(70);
  });
  it("reserves space for grouping separators and six-digit or larger values", () => {
    expect(logChartAxisWidth(["0", "100,000"], 100_000)).toBe(70);
    expect(logChartAxisWidth(["0", "1,000,000,000"], 1_000_000_000)).toBeGreaterThan(100);
  });
});
