import { expect, test } from "@playwright/test";
import {
  isCalendarDate,
  matchesProjectDate,
  readProjectDateFilter,
} from "../src/lib/project-dates";

test("calendar filters use the venue date around midnight and reject invalid dates", () => {
  const selected = readProjectDateFilter(
    new URLSearchParams("date=custom&customDate=2026-12-05"),
  );
  expect(
    matchesProjectDate("2026-12-06T01:00:00Z", "America/Denver", selected),
  ).toBe(true);
  expect(matchesProjectDate("2026-12-06T01:00:00Z", "UTC", selected)).toBe(
    false,
  );
  expect(isCalendarDate("2024-02-29")).toBe(true);
  expect(isCalendarDate("2026-02-29")).toBe(false);
  expect(isCalendarDate("2026-13-01")).toBe(false);
  expect(readProjectDateFilter(new URLSearchParams("date=unknown")).mode).toBe(
    "any",
  );
});
