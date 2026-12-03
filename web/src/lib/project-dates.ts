import { PREVIEW_TODAY } from "./projects";

export const DATE_MODES = [
  "any",
  "today",
  "weekend",
  "range",
  "custom",
] as const;
export type DateMode = (typeof DATE_MODES)[number];
export type ProjectDateFilter = {
  mode: DateMode;
  startDate: string;
  endDate: string;
  customDate: string;
};

export function isCalendarDate(value: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || value.startsWith("0000"))
    return false;
  const date = new Date(`${value}T00:00:00Z`);
  return (
    Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value
  );
}

export function readProjectDateFilter(
  query: Pick<URLSearchParams, "get">,
): ProjectDateFilter {
  const requested = query.get("date");
  const mode = DATE_MODES.includes(requested as DateMode)
    ? (requested as DateMode)
    : "any";
  const readDate = (key: string) => {
    const value = query.get(key) || "";
    return isCalendarDate(value) ? value : "";
  };
  return {
    mode,
    startDate: readDate("startDate"),
    endDate: readDate("endDate"),
    customDate: readDate("customDate"),
  };
}

function selectedBounds(
  filter: ProjectDateFilter,
): [string, string] | undefined {
  if (filter.mode === "today") return [PREVIEW_TODAY, PREVIEW_TODAY];
  if (filter.mode === "weekend") return ["2026-12-05", "2026-12-06"];
  if (filter.mode === "custom" && isCalendarDate(filter.customDate))
    return [filter.customDate, filter.customDate];
  if (
    filter.mode === "range" &&
    isCalendarDate(filter.startDate) &&
    isCalendarDate(filter.endDate) &&
    filter.endDate >= filter.startDate
  )
    return [filter.startDate, filter.endDate];
}

export function matchesProjectDate(
  start: string,
  timezone: string,
  filter: ProjectDateFilter,
) {
  const bounds = selectedBounds(filter);
  if (!bounds) return true;
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone: timezone,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).formatToParts(new Date(start));
  const part = (type: string) =>
    parts.find((value) => value.type === type)!.value;
  const day = `${part("year").padStart(4, "0")}-${part("month")}-${part("day")}`;
  return day >= bounds[0] && day <= bounds[1];
}

export function projectDateFilterLabel(filter: ProjectDateFilter) {
  if (filter.mode === "today") return "Today";
  if (filter.mode === "weekend") return "This weekend";
  const bounds = selectedBounds(filter);
  if (!bounds) return undefined;
  // Literal separators keep server/browser text identical across ICU versions.
  const months = [
    "Jan",
    "Feb",
    "Mar",
    "Apr",
    "May",
    "Jun",
    "Jul",
    "Aug",
    "Sep",
    "Oct",
    "Nov",
    "Dec",
  ];
  const parts = (value: string) => {
    const [year, month, day] = value.split("-").map(Number);
    return { year, month: months[month - 1], day };
  };
  const start = parts(bounds[0]);
  const end = parts(bounds[1]);
  const full = (date: typeof start) =>
    `${date.month} ${date.day}, ${date.year}`;
  if (bounds[0] === bounds[1]) return full(start);
  if (start.year !== end.year) return `${full(start)} – ${full(end)}`;
  if (start.month === end.month)
    return `${start.month} ${start.day}–${end.day}, ${start.year}`;
  return `${start.month} ${start.day} – ${end.month} ${end.day}, ${start.year}`;
}
