"use client";

import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type KeyboardEvent,
} from "react";
import { createPortal } from "react-dom";
import { Check, ChevronDown, MapPin } from "lucide-react";
import type { Project, ProjectLocation } from "@/lib/projects";

export function LocationSummary({ location }: { location: ProjectLocation }) {
  return (
    <span className="location-summary">
      <MapPin size={16} aria-hidden="true" />
      <span>
        <strong>{location.name}</strong>
        {location.address !== location.name && <span>{location.address}</span>}
        <span>{location.city}</span>
      </span>
    </span>
  );
}

type PopupPosition = {
  top: number;
  left: number;
  width: number;
  maxHeight: number;
  above: boolean;
};

export function ProjectLocationPicker({
  locations,
  location,
  onChange,
}: {
  locations: Project["locations"];
  location: ProjectLocation;
  onChange: (locationId: string) => void;
}) {
  const [open, setOpen] = useState(false);
  const selectedIndex = Math.max(
    0,
    locations.findIndex((venue) => venue.id === location.id),
  );
  const [activeIndex, setActiveIndex] = useState(selectedIndex);
  const [position, setPosition] = useState<PopupPosition | null>(null);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const listbox = useRef<HTMLUListElement>(null);
  const typeahead = useRef({ text: "", time: 0 });
  const labelId = "project-location-label";
  const valueId = "project-location-value";
  const listboxId = "project-location-options";
  const optionId = (index: number) => `${listboxId}-${index}`;

  useEffect(() => {
    setOpen(false);
    setActiveIndex(selectedIndex);
  }, [location.id, selectedIndex]);

  useEffect(() => {
    if (!open) return;
    function closeOutside(event: Event) {
      const target = event.target as Node;
      if (!root.current?.contains(target) && !listbox.current?.contains(target))
        setOpen(false);
    }
    document.addEventListener("pointerdown", closeOutside);
    document.addEventListener("focusin", closeOutside);
    return () => {
      document.removeEventListener("pointerdown", closeOutside);
      document.removeEventListener("focusin", closeOutside);
    };
  }, [open]);

  useLayoutEffect(() => {
    if (!open) return;
    function placePopup() {
      if (!trigger.current) return;
      const rect = trigger.current.getBoundingClientRect();
      if (rect.bottom < 0 || rect.top > window.innerHeight) {
        setOpen(false);
        return;
      }
      const below = window.innerHeight - rect.bottom - 12;
      const above = rect.top - 12;
      const opensAbove = below < 280 && above > below;
      const width = Math.min(rect.width, window.innerWidth - 16);
      const next = {
        top: opensAbove ? rect.top - 6 : rect.bottom + 6,
        left: Math.max(8, Math.min(rect.left, window.innerWidth - width - 8)),
        width,
        maxHeight: Math.max(80, Math.min(360, opensAbove ? above : below)),
        above: opensAbove,
      };
      setPosition((current) =>
        current &&
        Object.keys(next).every(
          (key) =>
            current[key as keyof PopupPosition] ===
            next[key as keyof PopupPosition],
        )
          ? current
          : next,
      );
    }
    placePopup();
    window.addEventListener("resize", placePopup);
    window.addEventListener("scroll", placePopup, true);
    const observer = new ResizeObserver(placePopup);
    if (trigger.current) observer.observe(trigger.current);
    return () => {
      window.removeEventListener("resize", placePopup);
      window.removeEventListener("scroll", placePopup, true);
      observer.disconnect();
    };
  }, [open]);

  useEffect(() => {
    if (open && position)
      document
        .getElementById(optionId(activeIndex))
        ?.scrollIntoView({ block: "nearest" });
  }, [activeIndex, open, position?.maxHeight]);

  function show() {
    setActiveIndex(selectedIndex);
    setPosition(null);
    typeahead.current = { text: "", time: 0 };
    setOpen(true);
  }
  function choose(index: number, restoreFocus = true) {
    setOpen(false);
    if (locations[index].id !== location.id) onChange(locations[index].id);
    if (restoreFocus) trigger.current?.focus({ preventScroll: true });
  }
  function handleKeyDown(event: KeyboardEvent<HTMLElement>) {
    if (event.key === "Tab") {
      if (open) choose(activeIndex, false);
      return;
    }
    if (event.key === "Escape") {
      if (open) {
        event.preventDefault();
        setOpen(false);
        trigger.current?.focus({ preventScroll: true });
      }
      return;
    }
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      if (open) choose(activeIndex);
      else show();
      return;
    }
    if (["ArrowDown", "ArrowUp", "Home", "End"].includes(event.key)) {
      event.preventDefault();
      if (!open) show();
      if (event.key === "Home") setActiveIndex(0);
      else if (event.key === "End") setActiveIndex(locations.length - 1);
      else if (open)
        setActiveIndex(
          (index) =>
            (index + (event.key === "ArrowDown" ? 1 : -1) + locations.length) %
            locations.length,
        );
      return;
    }
    if (
      event.key.length === 1 &&
      !event.altKey &&
      !event.ctrlKey &&
      !event.metaKey
    ) {
      event.preventDefault();
      const now = Date.now();
      const text =
        (now - typeahead.current.time < 700 ? typeahead.current.text : "") +
        event.key.toLowerCase();
      typeahead.current = { text, time: now };
      const query = [...text].every((char) => char === text[0])
        ? text[0]
        : text;
      const start = open ? activeIndex : selectedIndex;
      const match = locations.findIndex((_, offset) =>
        locations[(start + offset + 1) % locations.length].name
          .toLowerCase()
          .startsWith(query),
      );
      if (!open) show();
      typeahead.current = { text, time: now };
      if (match >= 0) setActiveIndex((start + match + 1) % locations.length);
    }
  }

  return (
    <>
      <div className="project-location-picker" ref={root}>
        <div className="project-location-label">
          <span id={labelId}>Choose a location</span>
          <span className="location-count">{locations.length} locations</span>
        </div>
        <button
          id="project-location"
          ref={trigger}
          type="button"
          role="combobox"
          className="project-location-trigger"
          aria-labelledby={labelId}
          aria-describedby={valueId}
          aria-haspopup="listbox"
          aria-expanded={open}
          aria-controls={open ? listboxId : undefined}
          aria-activedescendant={open ? optionId(activeIndex) : undefined}
          onClick={() => (open ? setOpen(false) : show())}
          onKeyDown={handleKeyDown}
        >
          <span id={valueId}>
            <LocationSummary location={location} />
          </span>
          <ChevronDown size={16} aria-hidden="true" />
        </button>
      </div>
      {open &&
        createPortal(
          <ul
            id={listboxId}
            ref={listbox}
            role="listbox"
            aria-labelledby={labelId}
            className="project-location-listbox"
            style={{
              top: position?.top ?? 0,
              left: position?.left ?? 0,
              width: position?.width ?? 0,
              maxHeight: position?.maxHeight ?? 360,
              transform: position?.above ? "translateY(-100%)" : undefined,
              visibility: position ? "visible" : "hidden",
            }}
            onKeyDown={handleKeyDown}
          >
            {locations.map((venue, index) => (
              <li key={venue.id} role="presentation">
                <button
                  id={optionId(index)}
                  type="button"
                  role="option"
                  tabIndex={-1}
                  aria-selected={venue.id === location.id}
                  className="project-location-option"
                  data-active={activeIndex === index}
                  onPointerMove={() => setActiveIndex(index)}
                  onClick={() => choose(index)}
                >
                  <LocationSummary location={venue} />
                  {venue.id === location.id && (
                    <Check size={16} aria-hidden="true" />
                  )}
                </button>
              </li>
            ))}
          </ul>,
          document.body,
        )}
    </>
  );
}
