"use client";

import { useLayoutEffect, useRef, useState, type CSSProperties } from "react";
import { dateLabel, timeLabel, type ProjectLocation } from "@/lib/projects";
import { usePreview } from "./preview-state";

export function ProjectTimePicker({
  location,
  occurrenceId,
  heading,
  onChange,
}: {
  location: ProjectLocation;
  occurrenceId: string;
  heading: string;
  onChange: (occurrenceId: string) => void;
}) {
  const { remaining } = usePreview();
  const selectedIndex = location.occurrences.findIndex(
    (time) => time.id === occurrenceId,
  );
  const [expanded, setExpanded] = useState(selectedIndex >= 3);
  const hasMore = location.occurrences.length > 3;
  const showAll = hasMore && (expanded || selectedIndex >= 3);
  const times = showAll
    ? location.occurrences
    : location.occurrences.slice(0, 3);
  const list = useRef<HTMLDivElement>(null);
  const selectedCard = useRef<HTMLLabelElement>(null);
  const focusOnExpansion = useRef(false);
  const [viewport, setViewport] = useState({ height: 300, gutter: 0 });
  const listId = "project-time-slots";

  useLayoutEffect(() => {
    if (!showAll || !list.current) return;
    const area = list.current;
    const cards = Array.from(area.children) as HTMLElement[];
    function measure() {
      const fourth = cards[3];
      if (!fourth) return;
      const next = {
        height: fourth.offsetTop + fourth.getBoundingClientRect().height / 2,
        gutter: area.offsetWidth - area.clientWidth,
      };
      setViewport((current) =>
        current.height === next.height && current.gutter === next.gutter
          ? current
          : next,
      );
    }
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(area);
    cards.slice(0, 4).forEach((card) => observer.observe(card));
    return () => observer.disconnect();
  }, [showAll, location.id]);

  useLayoutEffect(() => {
    if (!showAll || !list.current) return;
    if (focusOnExpansion.current) {
      focusOnExpansion.current = false;
      list.current.scrollTop = 0;
      list.current.focus({ preventScroll: true });
    }
  }, [showAll]);

  useLayoutEffect(() => {
    if (!showAll || !list.current || !selectedCard.current) return;
    const area = list.current;
    const card = selectedCard.current;
    const bottom = card.offsetTop + card.offsetHeight;
    if (card.offsetTop < area.scrollTop) area.scrollTop = card.offsetTop;
    else if (bottom > area.scrollTop + area.clientHeight)
      area.scrollTop = bottom - area.clientHeight;
  }, [showAll, occurrenceId, viewport.height]);

  return (
    <fieldset
      className="occurrences"
      style={
        {
          "--time-slot-gutter": `${showAll ? viewport.gutter : 0}px`,
        } as CSSProperties
      }
    >
      <legend>
        <span>{heading}</span>
        <span aria-hidden="true">Needed</span>
      </legend>
      <div
        id={listId}
        ref={list}
        className="time-slot-list"
        data-expanded={showAll}
        role={showAll ? "region" : undefined}
        aria-label={showAll ? "Available project times" : undefined}
        tabIndex={showAll ? 0 : undefined}
        style={showAll ? { maxHeight: viewport.height } : undefined}
      >
        {times.map((time) => {
          const left = remaining(time);
          const chosen = occurrenceId === time.id;
          return (
            <label
              className={`occurrence ${chosen ? "chosen" : ""} ${left === 0 ? "full" : ""}`}
              key={time.id}
              ref={chosen ? selectedCard : undefined}
            >
              <input
                type="radio"
                name="occurrence"
                value={time.id}
                checked={chosen}
                disabled={left === 0}
                aria-label={`${dateLabel(time, location.timezone)}, ${timeLabel(time, location.timezone)}, ${left === 0 ? "Full; choose another time" : `${left} more needed`}`}
                onChange={() => {
                  if (showAll) setExpanded(true);
                  onChange(time.id);
                }}
              />
              <span className="occurrence-time">
                <strong>{dateLabel(time, location.timezone)}</strong>
                <span>{timeLabel(time, location.timezone)}</span>
              </span>
              <span className="occurrence-availability" aria-hidden="true">
                <strong>{left === 0 ? "Full" : left}</strong>
                {left > 0 && <span>more</span>}
              </span>
            </label>
          );
        })}
      </div>
      {hasMore && !showAll && (
        <button
          type="button"
          className="text-link time-slot-more"
          aria-expanded={false}
          aria-controls={listId}
          onClick={() => {
            focusOnExpansion.current = true;
            setExpanded(true);
          }}
        >
          More times
        </button>
      )}
    </fieldset>
  );
}
