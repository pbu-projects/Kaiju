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
  projectUrl,
  type Project,
  type LOCATIONS,
} from "@/lib/projects";
import { usePreview } from "./preview-state";

export function ProjectCard({
  project,
  location = "Salt Lake City, UT",
  occurrenceId,
}: {
  project: Project;
  location?: keyof typeof LOCATIONS;
  occurrenceId?: string;
}) {
  const { saved, toggleSaved, remaining } = usePreview();
  const isSaved = saved.includes(project.id);
  const occurrence =
    project.occurrences.find((o) => o.id === occurrenceId) ||
    project.occurrences.find((o) => remaining(o) > 0) ||
    project.occurrences[0];
  const href = `${projectUrl(project)}?shiftId=${occurrence.id}`;
  const distance = distanceMiles(project, location);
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
        <p className="card-meta">
          <CalendarDays size={15} aria-hidden="true" />
          {dateLabel(occurrence, project.timezone)}
          <span>·</span>
          {project.contribution === "items"
            ? "Drop-off"
            : `${hours} ${hours === 1 ? "hr" : "hrs"}`}
        </p>
        <p className="card-meta">
          <MapPin size={15} aria-hidden="true" />
          {distance === null
            ? "Wherever you call home"
            : `${distance.toFixed(1)} miles away · ${project.city.split(",")[0]}`}
        </p>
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
