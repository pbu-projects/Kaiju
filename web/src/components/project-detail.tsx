"use client";

import Link from "next/link";
import { useState } from "react";
import {
  Accessibility,
  Check,
  ChevronRight,
  Heart,
  MapPin,
  ShieldCheck,
  Users,
} from "lucide-react";
import {
  contributionLabels,
  dateLabel,
  projectUrl,
  timeLabel,
  type Project,
} from "@/lib/projects";
import { usePreview } from "./preview-state";

export function ProjectDetail({
  project,
  initialOccurrenceId,
}: {
  project: Project;
  initialOccurrenceId?: string;
}) {
  const { saved, toggleSaved, remaining } = usePreview();
  const [selected, setSelected] = useState(
    project.occurrences.find(
      (o) => o.id === initialOccurrenceId && remaining(o) > 0,
    )?.id ||
      project.occurrences.find((o) => remaining(o) > 0)?.id ||
      project.occurrences[0].id,
  );
  const occurrence = project.occurrences.find((o) => o.id === selected)!;
  return (
    <main id="main-content" className="content-width detail-page">
      <nav className="breadcrumbs" aria-label="Breadcrumb">
        <Link href="/projects">Discover</Link>
        <ChevronRight size={14} aria-hidden="true" />
        <Link
          href={`/projects?category=${encodeURIComponent(project.category)}${project.contribution === "remote" ? "&type=remote" : ""}`}
        >
          {project.category}
        </Link>
        <ChevronRight size={14} aria-hidden="true" />
        <span>Opportunity</span>
      </nav>
      <div className="detail-layout">
        <div>
          <div className="detail-photo-frame">
            <img
              className="detail-photo"
              src={`/images/${project.image}.jpg`}
              alt=""
            />
            <span className={`type-pill ${project.color}`}>
              {contributionLabels[project.contribution]}
            </span>
          </div>
          <div className="detail-heading">
            <h1>{project.title}</h1>
            <div className="org-line">
              <img
                className="org-avatar"
                src={project.organizerAvatar}
                alt=""
                width={40}
                height={40}
              />
              Posted by {project.organization}
            </div>
          </div>
          <div className="detail-facts">
            <span>
              <Users size={19} aria-hidden="true" />
              {project.minimumAge === 0
                ? "All ages welcome"
                : `Ages ${project.minimumAge}+`}
            </span>
            <span>
              <Users size={19} aria-hidden="true" />
              Groups up to {project.maxGroupSize}
            </span>
            {project.accessible && (
              <span>
                <Accessibility size={19} aria-hidden="true" />
                Wheelchair accessible
              </span>
            )}
          </div>
          <section className="detail-section">
            <p className="eyebrow">A little about this opportunity</p>
            <h2>Show up. Make someone’s day.</h2>
            <p>{project.description}</p>
          </section>
          <section className="detail-section">
            <h2>Good to know before you go</h2>
            <h3>What to bring</h3>
            <p>{project.bring}</p>
            <h3>Where we’ll meet</h3>
            <p>
              {project.address}
              <br />
              {project.city}
            </p>
            <p className="detail-timezone">
              All times are shown in Mountain Time, the opportunity’s local
              time.
            </p>
          </section>
          <div className="trust-note">
            <ShieldCheck size={24} aria-hidden="true" />
            <div>
              <strong>A clear plan, before you commit.</strong>
              <p>
                You’ll choose a time and group size before saving your preview
                signup. This is a sample listing.
              </p>
            </div>
          </div>
        </div>
        <aside className="booking-panel" aria-label="Choose a time">
          <p className="eyebrow">Make a little time for good</p>
          <h2>Find a time that fits.</h2>
          <p className="booking-location">
            <MapPin size={16} aria-hidden="true" />
            {project.city}
          </p>
          <fieldset className="occurrences">
            <legend>Available times</legend>
            {project.occurrences.map((o) => {
              const left = remaining(o);
              return (
                <label
                  className={`occurrence ${selected === o.id ? "chosen" : ""} ${left === 0 ? "full" : ""}`}
                  key={o.id}
                >
                  <input
                    type="radio"
                    name="occurrence"
                    value={o.id}
                    checked={selected === o.id}
                    disabled={left === 0}
                    onChange={() => setSelected(o.id)}
                  />
                  <span>
                    <strong>{dateLabel(o, project.timezone)}</strong>
                    <span>{timeLabel(o, project.timezone)}</span>
                    <small>
                      {left === 0
                        ? "Full · choose another time"
                        : `${left} of ${o.capacity} places available`}
                    </small>
                  </span>
                  {selected === o.id && <Check size={17} aria-hidden="true" />}
                </label>
              );
            })}
          </fieldset>
          {remaining(occurrence) > 0 ? (
            <Link
              className="button full-width"
              href={`${projectUrl(project)}/signup?shiftId=${occurrence.id}`}
            >
              Choose this time
            </Link>
          ) : (
            <p role="status">This time is full. Please choose another time.</p>
          )}
          <button
            className="button secondary full-width booking-save"
            aria-pressed={saved.includes(project.id)}
            onClick={() => toggleSaved(project.id)}
          >
            <Heart
              size={18}
              fill={saved.includes(project.id) ? "currentColor" : "none"}
              aria-hidden="true"
            />
            {saved.includes(project.id) ? "Saved" : "Save for later"}
          </button>
          <p className="booking-reassurance">
            No account needed.
            <br />
            You can change your mind later.
          </p>
          <div className="preview-note">
            Preview only: no real place will be booked.
          </div>
        </aside>
      </div>
    </main>
  );
}
