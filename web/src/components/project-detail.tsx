"use client";

import Link from "next/link";
import { useOptimistic, useTransition } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import {
  Accessibility,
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
  projectSelection,
  timeLabel,
  type Project,
} from "@/lib/projects";
import { usePreview } from "./preview-state";

export function ProjectDetail({
  project,
  initialLocationId,
  initialOccurrenceId,
}: {
  project: Project;
  initialLocationId?: string;
  initialOccurrenceId?: string;
}) {
  const { saved, toggleSaved, remaining } = usePreview();
  const router = useRouter();
  const query = useSearchParams();
  const [isPending, startTransition] = useTransition();
  const selection = projectSelection(
    project,
    query.get("locationId") || initialLocationId,
    query.get("shiftId") || initialOccurrenceId,
  );
  const [{ location, occurrence }, showSelection] = useOptimistic(selection);
  const availableTimeCount = location.occurrences.filter(
    (time) => remaining(time) > 0,
  ).length;
  const timeHeading = availableTimeCount > 1 ? "Choose a time" : "Time";
  function selectLocation(locationId: string, occurrenceId?: string) {
    const next = projectSelection(project, locationId, occurrenceId);
    startTransition(() => {
      showSelection(next);
      router.replace(
        projectUrl(project, {
          locationId: next.location.id,
          occurrenceId: next.occurrence.id,
        }),
        { scroll: false },
      );
    });
  }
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
            {project.locations.length > 1 && (
              <span>
                <MapPin size={19} aria-hidden="true" />
                {project.locations.length} locations
              </span>
            )}
            {location.accessible && (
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
            <p className="meeting-location">
              <strong>{location.name}</strong>
              <br />
              {location.address}
              <br />
              {location.city}
            </p>
            {project.locations.length > 1 && (
              <a className="text-link" href="#project-location">
                Choose another location
              </a>
            )}
            <p className="detail-timezone">
              Times are shown in this location’s local time.
            </p>
          </section>
          <div className="trust-note">
            <ShieldCheck size={24} aria-hidden="true" />
            <div>
              <strong>A clear plan, before you commit.</strong>
              <p>
                You’ll choose a time and group size before saving your signup.
              </p>
            </div>
          </div>
        </div>
        <aside
          className="booking-panel"
          aria-label={timeHeading}
          aria-busy={isPending}
        >
          <p className="eyebrow">Make a little time for good</p>
          <h2>Find a time that fits.</h2>
          {project.locations.length > 1 ? (
            <div className="project-location-picker">
              <label htmlFor="project-location">
                Choose a location{" "}
                <span>{project.locations.length} locations</span>
              </label>
              <select
                id="project-location"
                name="locationId"
                value={location.id}
                onChange={(event) => selectLocation(event.target.value)}
              >
                {project.locations.map((venue) => (
                  <option key={venue.id} value={venue.id}>
                    {venue.name}
                  </option>
                ))}
              </select>
            </div>
          ) : (
            <h3 className="project-location-heading">Location</h3>
          )}
          <p className="booking-location">
            <MapPin size={16} aria-hidden="true" />
            <span>
              <strong>{location.name}</strong>
              {location.address !== location.name && (
                <>
                  {location.address}
                  <br />
                </>
              )}
              {location.city}
            </span>
          </p>
          <fieldset className="occurrences">
            <legend>
              <span>{timeHeading}</span>
              <span aria-hidden="true">Needed</span>
            </legend>
            {location.occurrences.map((o) => {
              const left = remaining(o);
              return (
                <label
                  className={`occurrence ${occurrence.id === o.id ? "chosen" : ""} ${left === 0 ? "full" : ""}`}
                  key={o.id}
                >
                  <input
                    type="radio"
                    name="occurrence"
                    value={o.id}
                    checked={occurrence.id === o.id}
                    disabled={left === 0}
                    aria-label={`${dateLabel(o, location.timezone)}, ${timeLabel(o, location.timezone)}, ${left === 0 ? "Full; choose another time" : `${left} more needed`}`}
                    onChange={() => selectLocation(location.id, o.id)}
                  />
                  <span className="occurrence-time">
                    <strong>{dateLabel(o, location.timezone)}</strong>
                    <span>{timeLabel(o, location.timezone)}</span>
                  </span>
                  <span className="occurrence-availability" aria-hidden="true">
                    <strong>{left === 0 ? "Full" : left}</strong>
                    {left > 0 && <span>more</span>}
                  </span>
                </label>
              );
            })}
          </fieldset>
          {remaining(occurrence) > 0 ? (
            <Link
              className="button full-width"
              href={`${projectUrl(project)}/signup?${new URLSearchParams({ locationId: location.id, shiftId: occurrence.id })}`}
              aria-disabled={isPending}
              onClick={(event) => {
                if (isPending) event.preventDefault();
              }}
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
        </aside>
      </div>
    </main>
  );
}
