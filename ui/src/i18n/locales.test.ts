import { describe, expect, it } from "vitest";

const catalogs = import.meta.glob<Record<string, unknown>>("./locales/*.json", { eager: true, import: "default" });

function keys(catalog: Record<string, unknown>, prefix = ""): string[] {
  return Object.entries(catalog).flatMap(([name, value]) => {
    const path = `${prefix}${name}`;
    return value && typeof value === "object" && !Array.isArray(value)
      ? keys(value as Record<string, unknown>, `${path}.`)
      : [path];
  }).sort();
}

describe("Admin UI translation catalogs", () => {
  it("uses the same set of keys in all nine languages", () => {
    const expected = keys(catalogs["./locales/en.json"]);
    expect(Object.keys(catalogs)).toHaveLength(9);
    for (const [locale, catalog] of Object.entries(catalogs)) {
      expect(keys(catalog), locale).toEqual(expected);
    }
  });
});
