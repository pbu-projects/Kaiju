"use client";

import Link from "next/link";
import { useRef, useState, type FormEvent } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { CalendarDays, Check, CheckCircle2, MapPin, Users } from "lucide-react";
import {
  dateLabel,
  findProject,
  projectUrl,
  timeLabel,
  type Occurrence,
  type Project,
} from "@/lib/projects";
import { usePreview } from "./preview-state";

export function Signup({
  project,
  occurrence,
}: {
  project: Project;
  occurrence: Occurrence;
}) {
  const { reserve, remaining, hydrated } = usePreview();
  const router = useRouter();
  const lock = useRef(false);
  const [error, setError] = useState("");
  const [groupSize, setGroupSize] = useState(1);
  const [submitting, setSubmitting] = useState(false);
  const available = remaining(occurrence);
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
          : "We couldn’t save this preview signup. Please try again.",
      );
      lock.current = false;
      setSubmitting(false);
    }
  }
  return (
    <main id="main-content" className="content-width signup-page">
      <Link className="text-link" href={projectUrl(project)}>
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
              <span className="field-help">
                In the finished app, this is where your confirmation and
                manage-signup link will go.
              </span>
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
            <div className="preview-note">
              This saves a signup in this browser only. No real place is booked,
              no email is sent, and your name and email are not stored.
            </div>
            {error && (
              <p className="form-error" role="alert">
                {error} <Link href="/dashboard">View My plans</Link>
              </p>
            )}
            {available === 0 && (
              <p className="form-error" role="alert">
                This time is full.{" "}
                <Link href={projectUrl(project)}>Choose another time</Link>.
              </p>
            )}
            <button
              className="button full-width"
              type="submit"
              disabled={!hydrated || available === 0 || submitting}
            >
              {submitting ? "Saving your preview…" : "Save my preview signup"}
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
                  <strong>{dateLabel(occurrence, project.timezone)}</strong>
                  <br />
                  {timeLabel(occurrence, project.timezone)}
                </span>
              </li>
              <li>
                <MapPin size={19} aria-hidden="true" />
                <span>
                  {project.address}
                  <br />
                  {project.city}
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
  const occurrence = project?.occurrences.find(
    (o) => o.id === plan?.occurrenceId,
  );
  if (!hydrated)
    return (
      <main id="main-content" className="content-width empty-state">
        <p role="status">Loading your preview signup…</p>
      </main>
    );
  if (!plan || !project || !occurrence)
    return (
      <main id="main-content" className="content-width empty-state">
        <h1>We couldn’t find that preview signup.</h1>
        <p>
          Preview signups are stored only in the browser where you made them.
        </p>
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
      <h1>Your preview signup is saved.</h1>
      <p>
        {plan.groupSize === 1 ? "You’re" : `Your group of ${plan.groupSize} is`}{" "}
        on the preview list for <strong>{project.title}</strong>.
      </p>
      <div className="confirmation-summary">
        <strong>{dateLabel(occurrence, project.timezone)}</strong>
        <p>
          {timeLabel(occurrence, project.timezone)}
          <br />
          {project.address}, {project.city}
        </p>
        <p>
          <strong>What to bring</strong>
          <br />
          {project.bring}
        </p>
      </div>
      <div className="preview-note">
        No real reservation was made and no email was sent. In the finished app,
        you’ll receive a confirmation and a secure link to manage your signup.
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
