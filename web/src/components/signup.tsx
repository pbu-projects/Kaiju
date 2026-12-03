"use client";

import Link from "next/link";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { CalendarDays, CheckCircle2, MapPin, Users } from "lucide-react";
import {
  dateLabel,
  findProject,
  findProjectOccurrence,
  projectUrl,
  timeLabel,
  type Occurrence,
  type Project,
  type ProjectLocation,
} from "@/lib/projects";
import { usePreview } from "./preview-state";

export function Signup({
  project,
  location,
  occurrence,
}: {
  project: Project;
  location: ProjectLocation;
  occurrence: Occurrence;
}) {
  const { reserve, remaining, hydrated } = usePreview();
  const router = useRouter();
  const lock = useRef(false);
  const [error, setError] = useState("");
  const [groupSize, setGroupSize] = useState(1);
  const [submitting, setSubmitting] = useState(false);
  const [formReady, setFormReady] = useState(false);
  useEffect(() => setFormReady(true), []);
  const available = remaining(occurrence);
  const detailUrl = projectUrl(project, {
    locationId: location.id,
    occurrenceId: occurrence.id,
  });
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (lock.current) return;
    lock.current = true;
    setSubmitting(true);
    try {
      const id = reserve(project, occurrence, groupSize);
      router.push(`/confirmation?id=${id}`);
    } catch (e) {
      setError(
        e instanceof Error
          ? e.message
          : "We couldn’t save your signup. Please try again.",
      );
      lock.current = false;
      setSubmitting(false);
    }
  }
  return (
    <main id="main-content" className="content-width signup-page">
      <Link className="text-link" href={detailUrl}>
        Back to opportunity
      </Link>
      <div className="signup-layout">
        <section>
          <p className="eyebrow">A little time, well spent</p>
          <h1>Let’s make it happen.</h1>
          <p>You’ve found your good thing. Tell us who’s coming.</p>
          <form className="signup-form" onSubmit={submit}>
            <label>
              Your name
              <input
                name="name"
                autoComplete="name"
                required
                maxLength={100}
                placeholder="First and last name"
              />
            </label>
            <label>
              Email address
              <input
                name="email"
                type="email"
                autoComplete="email"
                required
                maxLength={254}
                placeholder="you@example.com"
              />
            </label>
            <label>
              How many people are coming?
              <input
                name="groupSize"
                type="number"
                min={1}
                max={Math.min(project.maxGroupSize, available)}
                step={1}
                required
                value={groupSize}
                onChange={(e) => setGroupSize(e.target.valueAsNumber)}
              />
              <span className="field-help">
                Up to {project.maxGroupSize} people per group. {available}{" "}
                places available.
              </span>
            </label>
            <label className="check-label">
              <input type="checkbox" required name="requirements" />
              I’ve read what to bring
              {project.minimumAge > 0
                ? `, and everyone in my group is ${project.minimumAge} or older`
                : ""}
              .
            </label>
            {error && (
              <p className="form-error" role="alert">
                {error} <Link href="/dashboard">View My plans</Link>
              </p>
            )}
            {available === 0 && (
              <p className="form-error" role="alert">
                This time is full.{" "}
                <Link href={detailUrl}>Choose another time</Link>.
              </p>
            )}
            <button
              className="button full-width"
              type="submit"
              disabled={
                !formReady || !hydrated || available === 0 || submitting
              }
            >
              {submitting ? "Saving your signup…" : "Save my signup"}
            </button>
            <p className="booking-reassurance">
              No account to create. No pressure to stay.
            </p>
          </form>
        </section>
        <aside className="signup-summary">
          <img src={`/images/${project.image}.jpg`} alt="" />
          <div>
            <span className="eyebrow">Your good thing</span>
            <h2>{project.title}</h2>
            <p>{project.organization}</p>
            <ul className="summary-facts">
              <li>
                <CalendarDays size={19} aria-hidden="true" />
                <span>
                  <strong>{dateLabel(occurrence, location.timezone)}</strong>
                  <br />
                  {timeLabel(occurrence, location.timezone)}
                </span>
              </li>
              <li>
                <MapPin size={19} aria-hidden="true" />
                <span>
                  <strong>{location.name}</strong>
                  <br />
                  {location.address}
                  <br />
                  {location.city}
                </span>
              </li>
              <li>
                <Users size={19} aria-hidden="true" />
                <span>
                  {project.minimumAge === 0
                    ? "All ages welcome"
                    : `Ages ${project.minimumAge}+`}{" "}
                  · groups up to {project.maxGroupSize}
                </span>
              </li>
            </ul>
          </div>
        </aside>
      </div>
    </main>
  );
}

export function Confirmation() {
  const query = useSearchParams();
  const { plans, hydrated } = usePreview();
  const plan = plans.find((p) => p.id === query.get("id"));
  const project = plan && findProject(plan.projectId);
  const selected =
    project && findProjectOccurrence(project, plan?.occurrenceId);
  const occurrence = selected?.occurrence;
  const location = selected?.location;
  if (!hydrated)
    return (
      <main id="main-content" className="content-width empty-state">
        <p role="status">Loading your signup…</p>
      </main>
    );
  if (!plan || !project || !occurrence || !location)
    return (
      <main id="main-content" className="content-width empty-state">
        <h1>We couldn’t find that signup.</h1>
        <p>Check My plans, or choose another opportunity to get started.</p>
        <Link className="button" href="/dashboard">
          View My plans
        </Link>
      </main>
    );
  return (
    <main id="main-content" className="confirmation-page content-width">
      <div className="confirmation-icon">
        <CheckCircle2 size={40} aria-hidden="true" />
      </div>
      <p className="eyebrow">A little good, on your calendar</p>
      <h1>Your signup is saved.</h1>
      <p>
        You’ve added <strong>{project.title}</strong> to your plans
        {plan.groupSize > 1 ? ` for your group of ${plan.groupSize}.` : "."}
      </p>
      <div className="confirmation-summary">
        <strong>{dateLabel(occurrence, location.timezone)}</strong>
        <p>
          {timeLabel(occurrence, location.timezone)}
          <br />
          <strong>{location.name}</strong>
          <br />
          {location.address}, {location.city}
        </p>
        <p>
          <strong>What to bring</strong>
          <br />
          {project.bring}
        </p>
      </div>
      <div className="empty-actions">
        <Link className="button" href="/dashboard">
          See My plans
        </Link>
        <Link className="button secondary" href="/projects">
          Keep exploring
        </Link>
      </div>
    </main>
  );
}
