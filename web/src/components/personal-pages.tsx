"use client";

import Link from "next/link";
import { CalendarDays, Heart, MapPin } from "lucide-react";
import {
  dateLabel,
  findProject,
  projects,
  projectUrl,
  timeLabel,
} from "@/lib/projects";
import { ProjectCard } from "./project-card";
import { usePreview } from "./preview-state";

export function SavedPage() {
  const { saved, hydrated } = usePreview();
  const selected = projects.filter((p) => saved.includes(p.id));
  return (
    <main id="main-content" className="content-width personal-page">
      <div className="page-intro">
        <p className="eyebrow">Keep a little good close</p>
        <h1>Your saved opportunities.</h1>
        <p>A few possibilities for whenever you’re ready.</p>
      </div>
      {!hydrated ? (
        <p role="status">Loading your saved opportunities…</p>
      ) : selected.length ? (
        <div className="project-grid">
          {selected.map((p) => (
            <ProjectCard project={p} key={p.id} />
          ))}
        </div>
      ) : (
        <section className="empty-state">
          <Heart size={36} aria-hidden="true" />
          <h2>Something will speak to you.</h2>
          <p>Tap the heart on an opportunity to keep it here.</p>
          <Link className="button" href="/projects">
            Find your next good thing
          </Link>
        </section>
      )}
      <p className="preview-calendar">Saved in this browser for the preview.</p>
    </main>
  );
}
export function DashboardPage() {
  const { plans, cancel, hydrated } = usePreview();
  return (
    <main id="main-content" className="content-width personal-page">
      <div className="page-intro">
        <p className="eyebrow">Good things to look forward to</p>
        <h1>A little good in your plans.</h1>
        <p>Your preview commitments, all in one place.</p>
      </div>
      {!hydrated ? (
        <p role="status">Loading your plans…</p>
      ) : plans.length ? (
        <div className="plan-list">
          {plans.map((plan) => {
            const p = findProject(plan.projectId);
            const o = p?.occurrences.find(
              (shift) => shift.id === plan.occurrenceId,
            );
            if (!p || !o) return null;
            return (
              <article className={`plan-card ${plan.status}`} key={plan.id}>
                <img src={`/images/${p.image}.jpg`} alt="" />
                <div>
                  <span className={`plan-status ${plan.status}`}>
                    {plan.status === "active"
                      ? "Preview signup saved"
                      : "Cancelled in this preview"}
                  </span>
                  <h2>
                    <Link href={projectUrl(p)}>{p.title}</Link>
                  </h2>
                  <p>{p.organization}</p>
                  <p className="card-meta">
                    <CalendarDays size={16} aria-hidden="true" />
                    {dateLabel(o, p.timezone)} · {timeLabel(o, p.timezone)}
                  </p>
                  <p className="card-meta">
                    <MapPin size={16} aria-hidden="true" />
                    {p.city} · {plan.groupSize}{" "}
                    {plan.groupSize === 1 ? "person" : "people"}
                  </p>
                </div>
                {plan.status === "active" ? (
                  <button
                    className="button secondary"
                    onClick={() => cancel(plan.id)}
                  >
                    Cancel preview signup
                  </button>
                ) : (
                  <Link className="text-link" href={projectUrl(p)}>
                    Find another time
                  </Link>
                )}
              </article>
            );
          })}
        </div>
      ) : (
        <section className="empty-state">
          <CalendarDays size={36} aria-hidden="true" />
          <h2>Your next good thing is out there.</h2>
          <p>
            Choose an opportunity and a time. Your preview signup will appear
            here.
          </p>
          <Link className="button" href="/projects">
            Explore opportunities
          </Link>
        </section>
      )}
      <div className="preview-note">
        These are browser-local preview plans. No real organizations have been
        contacted and no real places are reserved.
      </div>
    </main>
  );
}
