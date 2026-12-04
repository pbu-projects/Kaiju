"use client";

import {
  createContext,
  useContext,
  useEffect,
  useState,
  type ReactNode,
} from "react";
import {
  findProjectOccurrence,
  type Occurrence,
  type Project,
} from "@/lib/projects";

type Plan = {
  id: string;
  projectId: string;
  occurrenceId: string;
  groupSize: number;
  status: "active" | "cancelled";
};
type State = {
  saved: string[];
  plans: Plan[];
  hydrated: boolean;
  toggleSaved: (id: string) => void;
  reserve: (
    project: Project,
    occurrence: Occurrence,
    groupSize: number,
  ) => string;
  cancel: (id: string) => void;
  remaining: (occurrence: Occurrence) => number;
};
const Context = createContext<State | null>(null);
const STORAGE_KEY = "justserve-preview-v1";

export function PreviewProvider({ children }: { children: ReactNode }) {
  const [saved, setSaved] = useState<string[]>([]);
  const [plans, setPlans] = useState<Plan[]>([]);
  const [hydrated, setHydrated] = useState(false);
  useEffect(() => {
    try {
      const raw = JSON.parse(localStorage.getItem(STORAGE_KEY) || "{}");
      if (Array.isArray(raw.saved))
        setSaved(raw.saved.filter((id: unknown) => typeof id === "string"));
      if (Array.isArray(raw.plans))
        setPlans(
          raw.plans.filter(
            (p: Partial<Plan>) =>
              typeof p.id === "string" &&
              typeof p.projectId === "string" &&
              typeof p.occurrenceId === "string" &&
              Number.isInteger(p.groupSize) &&
              Number(p.groupSize) > 0 &&
              (p.status === "active" || p.status === "cancelled"),
          ),
        );
    } catch {
      /* A blocked or outdated browser store must not break public browsing. */
    }
    setHydrated(true);
  }, []);
  useEffect(() => {
    if (hydrated) {
      try {
        localStorage.setItem(STORAGE_KEY, JSON.stringify({ saved, plans }));
      } catch {
        /* This preview also works without persistent storage. */
      }
    }
  }, [saved, plans, hydrated]);
  function remaining(occurrence: Occurrence) {
    return Math.max(
      0,
      occurrence.capacity -
        occurrence.filled -
        plans
          .filter(
            (p) => p.occurrenceId === occurrence.id && p.status === "active",
          )
          .reduce((n, p) => n + p.groupSize, 0),
    );
  }
  function reserve(
    project: Project,
    occurrence: Occurrence,
    groupSize: number,
  ) {
    if (!hydrated)
      throw new Error("Please wait a moment while we load your plans.");
    if (!findProjectOccurrence(project, occurrence.id))
      throw new Error("Choose a time at one of this project’s locations.");
    if (
      plans.some(
        (p) => p.occurrenceId === occurrence.id && p.status === "active",
      )
    )
      throw new Error(
        "You already have a signup for this time. You can manage it in My plans.",
      );
    if (
      !Number.isInteger(groupSize) ||
      groupSize < 1 ||
      groupSize > project.maxGroupSize
    )
      throw new Error(
        `Choose a group size between 1 and ${project.maxGroupSize}.`,
      );
    if (groupSize > remaining(occurrence))
      throw new Error(
        "There aren’t enough places for that group. Choose another time or a smaller group.",
      );
    const id = crypto.randomUUID();
    setPlans((current) => [
      ...current,
      {
        id,
        projectId: project.id,
        occurrenceId: occurrence.id,
        groupSize,
        status: "active",
      },
    ]);
    return id;
  }
  return (
    <Context.Provider
      value={{
        saved,
        plans,
        hydrated,
        toggleSaved: (id) =>
          setSaved((s) =>
            s.includes(id) ? s.filter((x) => x !== id) : [...s, id],
          ),
        reserve,
        cancel: (id) =>
          setPlans((p) =>
            p.map((item) =>
              item.id === id ? { ...item, status: "cancelled" } : item,
            ),
          ),
        remaining,
      }}
    >
      {children}
    </Context.Provider>
  );
}
export function usePreview() {
  const state = useContext(Context);
  if (!state) throw new Error("PreviewProvider is required");
  return state;
}
