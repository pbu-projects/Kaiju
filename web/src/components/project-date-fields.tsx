"use client";

import { useEffect, useId, useRef, useState, type FormEvent } from "react";
import { isCalendarDate, type ProjectDateFilter } from "@/lib/project-dates";

export function ProjectDateFields({
  selection,
  onApply,
}: {
  selection: ProjectDateFilter;
  onApply: (values: Record<string, string>) => void;
}) {
  const range = selection.mode === "range";
  const [ready, setReady] = useState(false);
  const [startDate, setStartDate] = useState(selection.startDate);
  const [endDate, setEndDate] = useState(selection.endDate);
  const [customDate, setCustomDate] = useState(selection.customDate);
  const [error, setError] = useState<{ field: string; message: string } | null>(
    null,
  );
  const form = useRef<HTMLFormElement>(null);
  const errorId = useId();

  useEffect(() => {
    setReady(true);
    setStartDate(selection.startDate);
    setEndDate(selection.endDate);
    setCustomDate(selection.customDate);
    setError(null);
  }, [selection.startDate, selection.endDate, selection.customDate]);

  function invalid(field: string, message: string) {
    setError({ field, message });
    (
      form.current?.elements.namedItem(field) as HTMLInputElement | null
    )?.focus();
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (range) {
      if (!isCalendarDate(startDate))
        return invalid("startDate", "Choose a valid start date.");
      if (!isCalendarDate(endDate))
        return invalid("endDate", "Choose a valid end date.");
      if (endDate < startDate)
        return invalid("endDate", "End date must be on or after start date.");
      onApply({ date: "range", startDate, endDate });
    } else {
      if (!isCalendarDate(customDate))
        return invalid("customDate", "Choose a valid date.");
      onApply({ date: "custom", customDate });
    }
    setError(null);
  }
  return (
    <form
      ref={form}
      className="date-filter-fields"
      data-mode={selection.mode}
      onSubmit={submit}
      noValidate
    >
      {range ? (
        <>
          <label>
            Start date
            <input
              type="date"
              name="startDate"
              disabled={!ready}
              required
              value={startDate}
              aria-invalid={error?.field === "startDate" || undefined}
              aria-describedby={
                error?.field === "startDate" ? errorId : undefined
              }
              onChange={(event) => {
                setStartDate(event.target.value);
                setError(null);
              }}
            />
          </label>
          <label>
            End date
            <input
              type="date"
              name="endDate"
              disabled={!ready}
              required
              value={endDate}
              min={startDate || undefined}
              aria-invalid={error?.field === "endDate" || undefined}
              aria-describedby={
                error?.field === "endDate" ? errorId : undefined
              }
              onChange={(event) => {
                setEndDate(event.target.value);
                setError(null);
              }}
            />
          </label>
        </>
      ) : (
        <label>
          Choose a date
          <input
            type="date"
            name="customDate"
            disabled={!ready}
            required
            value={customDate}
            aria-invalid={error?.field === "customDate" || undefined}
            aria-describedby={
              error?.field === "customDate" ? errorId : undefined
            }
            onChange={(event) => {
              setCustomDate(event.target.value);
              setError(null);
            }}
          />
        </label>
      )}
      <button className="button secondary date-apply" type="submit" disabled={!ready}>
        Apply dates
      </button>
      {error && (
        <p id={errorId} role="alert" className="date-filter-error">
          {error.message}
        </p>
      )}
    </form>
  );
}
