"use client";

import Link from "next/link";
import {
  CalendarDays,
  Heart,
  MapPin,
  Monitor,
  Package,
  Users,
} from "lucide-react";
import {
  dateLabel,
  distanceMiles,
  findProjectOccurrence,
  projectUrl,
  type Project,
  type LOCATIONS,
} from "@/lib/projects";
import { usePreview } from "./preview-state";

export function ProjectCard({
  project,
  searchLocation = "Salt Lake City, UT",
  locationId,
  occurrenceId,
}: {
  project: Project;
  searchLocation?: keyof typeof LOCATIONS;
  locationId?: string;
  occurrenceId?: string;
}) {
  const { saved, toggleSaved, remaining } = usePreview();
  const isSaved = saved.includes(project.id);
  const requested = findProjectOccurrence(project, occurrenceId);
  const venue =
    requested?.location ||
    project.locations.find((l) => l.id === locationId) ||
    [...project.locations].sort(
      (a, b) =>
        distanceMiles(a, searchLocation) - distanceMiles(b, searchLocation),
    )[0];
  const occurrence =
    requested?.occurrence ||
    venue.occurrences.find((o) => remaining(o) > 0) ||
    venue.occurrences[0];
  const href = projectUrl(project, {
    locationId: venue.id,
    occurrenceId: occurrence.id,
  });
  const distance =
    project.contribution === "remote"
      ? null
      : distanceMiles(venue, searchLocation);
  const hours =
    (new Date(occurrence.end).getTime() -
      new Date(occurrence.start).getTime()) /
    3600000;
  const type =
    project.contribution === "in-person"
      ? "In person"
      : project.contribution === "items"
        ? "Donation drive"
        : "From home";
  const Icon =
    project.contribution === "remote"
      ? Monitor
      : project.contribution === "items"
        ? Package
        : Users;
  return (
    <article className="project-card">
      <div className="card-image">
        <img src={`/images/${project.image}.jpg`} alt="" loading="lazy" />
        <span className={`type-pill ${project.color}`}>
          <Icon size={14} aria-hidden="true" />
          {type}
        </span>
        <button
          type="button"
          className={`save-button ${isSaved ? "is-saved" : ""}`}
          aria-label={`${isSaved ? "Unsave" : "Save"} ${project.title}`}
          aria-pressed={isSaved}
          onClick={() => toggleSaved(project.id)}
        >
          <Heart
            size={19}
            fill={isSaved ? "currentColor" : "none"}
            aria-hidden="true"
          />
        </button>
      </div>
      <div className="card-body">
        <div className="org-line">
          <img
            className="org-avatar"
            src={project.organizerAvatar}
            alt=""
            width={32}
            height={32}
            loading="lazy"
          />
          {project.organization}
        </div>
        <h3>
          <Link className="project-card-link" href={href}>
            {project.title}
          </Link>
        </h3>
        <div className="card-details">
          <div className="card-meta card-detail">
            <CalendarDays size={15} aria-hidden="true" />
            <div>
              <p>
                {dateLabel(occurrence, venue.timezone)} ·{" "}
                {project.contribution === "items"
                  ? "Drop-off"
                  : `${hours} ${hours === 1 ? "hr" : "hrs"}`}{" "}
                {venue.occurrences.length > 1 && (
                  <span className="card-option-count">
                    ({venue.occurrences.length} dates/times)
                  </span>
                )}
              </p>
            </div>
          </div>
          <div className="card-meta card-detail">
            <MapPin size={15} aria-hidden="true" />
            <div>
              <p>
                {distance === null
                  ? "Wherever you call home"
                  : `${distance.toFixed(1)} miles away · ${project.locations.length > 1 ? venue.name : venue.city.split(",")[0]}`}{" "}
                {project.locations.length > 1 && (
                  <span className="card-option-count">
                    ({project.locations.length} locations)
                  </span>
                )}
              </p>
            </div>
          </div>
        </div>
        <div className="card-bottom">
          <span>
            {project.minimumAge === 0
              ? "All ages welcome"
              : `Ages ${project.minimumAge}+`}
          </span>
          <span className="capacity">{remaining(occurrence)} more needed</span>
        </div>
      </div>
    </article>
  );
}
