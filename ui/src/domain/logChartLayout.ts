/** Match the upstream width tiers while reserving extra space for longer formatted labels. */
export function logChartAxisWidth(labels: readonly string[], largestTotal: number): number {
  const minimum = largestTotal > 100_000 ? 70 : largestTotal >= 10_000 ? 65 : 55;
  return Math.max(minimum, ...labels.map((label) => label.length * 8 + 14));
}
