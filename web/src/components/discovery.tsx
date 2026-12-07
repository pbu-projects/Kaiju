"use client";

import { useState } from "react";
import Image from "next/image";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import {
  BookOpen,
  Check,
  ChevronDown,
  HeartHandshake,
  Leaf,
  MapPin,
  Search,
  ShoppingBasket,
  SlidersHorizontal,
  X,
} from "lucide-react";
import {
  DEFAULT_LOCATION,
  LOCATIONS,
  contributionLabels,
  distanceMiles,
  projects,
  type Contribution,
} from "@/lib/projects";
import { ProjectCard } from "./project-card";
import { usePreview } from "./preview-state";
import {
  matchesProjectDate,
  projectDateFilterLabel,
  readProjectDateFilter,
} from "@/lib/project-dates";
import { ProjectDateFields } from "./project-date-fields";

export function SearchForm({ compact = false }: { compact?: boolean }) {
  const search = useSearchParams();
  return (
    <form
      action="/projects"
      className={`search-form ${compact ? "compact" : ""}`}
      role="search"
    >
      <label className="search-keyword">
        <Search size={21} aria-hidden="true" />
        <span className="sr-only">Search opportunities</span>
        <input
          name="q"
          placeholder="What would you love to do?"
          defaultValue={search.get("q") || ""}
        />
      </label>
      <label className="search-location">
        <MapPin size={20} aria-hidden="true" />
        <span className="sr-only">Search location</span>
        <select
          name="location"
          defaultValue={search.get("location") || DEFAULT_LOCATION}
        >
          {Object.keys(LOCATIONS).map((l) => (
            <option key={l}>{l}</option>
          ))}
        </select>
        <ChevronDown size={16} aria-hidden="true" />
      </label>
      <button className="button" type="submit">
        Find opportunities
      </button>
    </form>
  );
}

export function HomePage() {
  const featured = projects
    .filter(
      (p) =>
        p.contribution !== "remote" &&
        p.locations.some(
          (venue) => distanceMiles(venue, DEFAULT_LOCATION) < 25,
        ),
    )
    .slice(0, 3);
  return (
    <main id="main-content" className="home-page">
      <section className="hero" aria-labelledby="home-heading">
        <div className="hero-backdrop" aria-hidden="true">
          <img
            className="hero-photo"
            src="/images/hero-community.jpg"
            alt=""
            width={2800}
            height={1860}
            fetchPriority="high"
          />
        </div>
        <div className="hero-overlay" aria-hidden="true" />
        <div className="hero-inner content-width">
          <div className="hero-grid">
            <div className="hero-copy">
              <p className="eyebrow">A little time. A lasting difference.</p>
              <h1 id="home-heading">
                This is where <br />
                <span>connection and</span> <br />
                <span>purpose</span> meet.
              </h1>
              <p className="hero-description">
                Find a way to help that feels like you.
                <br className="desktop-break" /> Local opportunities. Good
                people. Real connection.
              </p>
              <div className="hero-note">
                <span className="stacked-avatars" aria-hidden="true">
                  <img
                    src="/images/organizers/pantry.jpg"
                    alt=""
                    width={37}
                    height={37}
                  />
                  <img
                    src="/images/organizers/garden.jpg"
                    alt=""
                    width={37}
                    height={37}
                  />
                  <img
                    src="/images/organizers/river.jpg"
                    alt=""
                    width={37}
                    height={37}
                  />
                </span>
                <span>
                  There’s a place for everyone.
                  <br />
                  <strong>Including you.</strong>
                </span>
              </div>
            </div>
            <div className="hero-floating">
              <span className="hero-sticker">
                Small acts.
                <br />
                Big Impact.
                <HeartHandshake aria-hidden="true" />
              </span>
            </div>
          </div>
          <div className="hero-search" aria-label="Find a way to help">
            <SearchForm />
            <p>
              <Check size={14} aria-hidden="true" />
              Free to find. Free to join.
            </p>
          </div>
        </div>
      </section>
      <section className="content-width category-section">
        <p className="eyebrow">A cause close to your heart</p>
        <div className="category-grid">
          {[
            {
              name: "All opportunities",
              Icon: HeartHandshake,
              color: "peach",
              category: "",
            },
            {
              name: "Food & Shelter",
              Icon: ShoppingBasket,
              color: "lavender",
              category: "Food & Shelter",
            },
            {
              name: "Our environment",
              Icon: Leaf,
              color: "sage",
              category: "Environment",
            },
            {
              name: "Learning & literacy",
              Icon: BookOpen,
              color: "butter",
              category: "Education",
            },
          ].map(({ name, Icon, color, category }) => (
            <Link
              className="category-item"
              key={name}
              href={`/projects?${new URLSearchParams({ category, ...(category === "Education" ? { type: "remote" } : {}) })}`}
            >
              <span className={`category-icon ${color}`}>
                <Icon size={26} strokeWidth={1.5} aria-hidden="true" />
              </span>
              <span>{name}</span>
            </Link>
          ))}
        </div>
      </section>
      <section className="content-width featured-section">
        <div className="section-heading">
          <div>
            <p className="eyebrow">Good things, right around the corner</p>
            <h2>A little closer to your community.</h2>
            <p>
              <MapPin size={15} aria-hidden="true" /> Opportunities near Salt
              Lake City, UT
            </p>
          </div>
          <Link className="text-link" href="/projects">
            Explore all opportunities
          </Link>
        </div>
        <div className="project-grid">
          {featured.map((p) => (
            <ProjectCard project={p} key={p.id} />
          ))}
        </div>
      </section>
      <section className="content-width invitation">
        <div className="invitation-copy">
          <span className="eyebrow">Make room for a little good</span>
          <h2>
            Your Saturday could
            <br />
            mean someone’s everything.
          </h2>
          <p>
            You don’t need special skills or a whole day.
            <br />
            Just a little time and a place to start.
          </p>
          <Link className="button" href="/projects?date=weekend">
            Find something this weekend
          </Link>
        </div>
        <div className="invitation-media">
          <Image
            src="/images/service-yardwork.png"
            alt="Neighbors sharing a laugh while planting flowers and spreading mulch in a yard."
            width={1536}
            height={1024}
            sizes="(max-width: 760px) 100vw, 50vw"
            loading="lazy"
          />
        </div>
      </section>
    </main>
  );
}

export function DiscoveryPage() {
  const { remaining } = usePreview();
  const query = useSearchParams();
  const router = useRouter();
  const [filtersOpen, setFiltersOpen] = useState(() =>
    ["range", "custom"].includes(query.get("date") || ""),
  );
  const q = query.get("q") || "";
  const rawLocation = query.get("location") || DEFAULT_LOCATION;
  const location = Object.hasOwn(LOCATIONS, rawLocation)
    ? (rawLocation as keyof typeof LOCATIONS)
    : DEFAULT_LOCATION;
  const type = query.get("type") || "all";
  const category = query.get("category") || "";
  const requestedRadius = Number(query.get("radius") || 25);
  const radius = [25, 50, 100].includes(requestedRadius) ? requestedRadius : 25;
  const dateFilter = readProjectDateFilter(query);
  const date = dateFilter.mode;
  const dateFilterLabel = projectDateFilterLabel(dateFilter);
  const group = Math.max(1, Number(query.get("group") || 1));
  const sort = query.get("sort") || "distance";
  function update(name: string, value: string) {
    const params = new URLSearchParams(query);
    if (name === "date")
      ["startDate", "endDate", "customDate"].forEach((key) =>
        params.delete(key),
      );
    if (value && !(name === "date" && value === "any")) params.set(name, value);
    else params.delete(name);
    router.replace(`/projects?${params}`, { scroll: false });
  }
  function applyDates(values: Record<string, string>) {
    const params = new URLSearchParams(query);
    ["startDate", "endDate", "customDate"].forEach((key) => params.delete(key));
    Object.entries(values).forEach(([key, value]) => params.set(key, value));
    router.replace(`/projects?${params}`, { scroll: false });
  }
  const results = projects
    .flatMap((project) => {
      if (
        (type !== "all" && project.contribution !== type) ||
        (project.contribution === "remote" && type !== "remote") ||
        (category && project.category !== category) ||
        project.maxGroupSize < group
      )
        return [];
      const candidates = project.locations
        .flatMap((venue) => {
          const miles =
            project.contribution === "remote"
              ? 0
              : distanceMiles(venue, location);
          const text = `${project.title} ${project.organization} ${project.description} ${venue.name} ${venue.address} ${venue.city}`;
          if (
            miles > radius ||
            (q && !text.toLowerCase().includes(q.toLowerCase())) ||
            (query.get("accessible") === "true" && !venue.accessible)
          )
            return [];
          const matchingTimes = venue.occurrences.filter((o) =>
            matchesProjectDate(o.start, venue.timezone, dateFilter),
          );
          const occurrence =
            matchingTimes.find((o) => remaining(o) >= group) ||
            (group === 1 ? matchingTimes[0] : undefined);
          return occurrence ? [{ project, venue, occurrence, miles }] : [];
        })
        .sort((a, b) =>
          sort === "date"
            ? a.occurrence.start.localeCompare(b.occurrence.start)
            : a.miles - b.miles,
        );
      return candidates.length ? [candidates[0]] : [];
    })
    .sort((a, b) =>
      sort === "date"
        ? a.occurrence.start.localeCompare(b.occurrence.start)
        : a.miles - b.miles,
    );
  const activeFilters = [
    category && { key: "category", label: category },
    dateFilterLabel && {
      key: "date",
      label: dateFilterLabel,
    },
    group > 1 && { key: "group", label: `Group of ${group}` },
    query.get("accessible") === "true" && {
      key: "accessible",
      label: "Wheelchair accessible",
    },
  ].filter(Boolean) as { key: string; label: string }[];
  return (
    <main id="main-content" className="content-width discovery-page">
      <div className="page-intro">
        <p className="eyebrow">Find your kind of good</p>
        <h1>A little time. So many possibilities.</h1>
        <p>Start nearby. Follow what matters to you.</p>
      </div>
      <SearchForm compact />
      <div className="discovery-toolbar">
        <div className="chips" aria-label="Ways to help">
          {[["all", "All nearby"], ...Object.entries(contributionLabels)].map(
            ([value, label]) => (
              <button
                key={value}
                className={`chip ${type === value ? "selected" : ""}`}
                aria-pressed={type === value}
                onClick={() => update("type", value)}
              >
                {label}
              </button>
            ),
          )}
        </div>
        <button
          className={`filter-toggle ${filtersOpen ? "selected" : ""}`}
          aria-expanded={filtersOpen}
          aria-controls="search-filters"
          onClick={() => setFiltersOpen(!filtersOpen)}
        >
          <SlidersHorizontal size={17} aria-hidden="true" /> Filters{" "}
          {activeFilters.length > 0 && `(${activeFilters.length})`}
        </button>
      </div>
      {filtersOpen && (
        <div id="search-filters" className="filter-panel">
          <div
            className="date-filter-group"
            data-advanced={date === "range" || date === "custom"}
          >
            <label className="date-filter-control">
              Date
              <select
                aria-label="Date"
                value={date}
                onChange={(event) => update("date", event.target.value)}
              >
                <option value="any">Any time</option>
                <option value="today">Today · Dec 2</option>
                <option value="weekend">This weekend · Dec 5–6</option>
                <option value="range">Date Range</option>
                <option value="custom">Custom Date</option>
              </select>
            </label>
            {(date === "range" || date === "custom") && (
              <ProjectDateFields
                key={date}
                selection={dateFilter}
                onApply={applyDates}
              />
            )}
          </div>
          <label>
            Distance
            <select
              value={radius}
              onChange={(e) => update("radius", e.target.value)}
            >
              <option value="25">Within 25 miles</option>
              <option value="50">Within 50 miles</option>
              <option value="100">Within 100 miles</option>
            </select>
          </label>
          <label>
            Cause
            <select
              value={category}
              onChange={(e) => update("category", e.target.value)}
            >
              <option value="">Any cause</option>
              {["Food & Shelter", "Environment", "Education"].map((c) => (
                <option key={c}>{c}</option>
              ))}
            </select>
          </label>
          <label>
            People in your group
            <select
              value={group}
              onChange={(e) => update("group", e.target.value)}
            >
              {[1, 2, 4, 6, 10, 12].map((n) => (
                <option key={n} value={n}>
                  {n === 1 ? "Just me" : `${n} people`}
                </option>
              ))}
            </select>
          </label>
          <label className="check-label">
            <input
              type="checkbox"
              checked={query.get("accessible") === "true"}
              onChange={(e) =>
                update("accessible", e.target.checked ? "true" : "")
              }
            />
            Wheelchair accessible
          </label>
        </div>
      )}
      {activeFilters.length > 0 && (
        <div className="active-filters">
          {activeFilters.map((f) => (
            <button
              key={f.key}
              onClick={() => update(f.key, "")}
              aria-label={`Remove ${f.label} filter`}
            >
              {f.label}
              <X size={14} aria-hidden="true" />
            </button>
          ))}
          <button
            onClick={() =>
              router.replace(
                `/projects?${new URLSearchParams({ location, ...(q ? { q } : {}) })}`,
                { scroll: false },
              )
            }
          >
            Clear filters
          </button>
        </div>
      )}
      <div className="results-heading">
        <div aria-live="polite">
          <strong>
            {results.length}{" "}
            {results.length === 1 ? "opportunity" : "opportunities"}
          </strong>
          <span>
            {type === "remote"
              ? " you can do from home"
              : ` within ${radius} miles of ${location}`}
          </span>
        </div>
        <label>
          Sort by{" "}
          <select
            aria-label="Sort opportunities"
            value={sort}
            onChange={(e) => update("sort", e.target.value)}
          >
            <option value="distance">Nearest first</option>
            <option value="date">Soonest first</option>
          </select>
        </label>
      </div>
      {results.length ? (
        <div className="project-grid results-grid">
          {results.map(({ project, venue, occurrence }) => (
            <ProjectCard
              key={project.id}
              project={project}
              searchLocation={location}
              locationId={venue.id}
              occurrenceId={occurrence.id}
            />
          ))}
        </div>
      ) : (
        <section className="empty-state">
          <Search size={34} aria-hidden="true" />
          <h2>Nothing matches that yet.</h2>
          <p>
            Try a wider area, another cause, or something you can do from home.
          </p>
          <div className="empty-actions">
            <button
              className="button"
              onClick={() =>
                router.replace(
                  `/projects?${new URLSearchParams({ location, radius: "100" })}`,
                )
              }
            >
              Explore a wider area
            </button>
            <Link className="button secondary" href="/projects?type=remote">
              Help from home
            </Link>
          </div>
        </section>
      )}
    </main>
  );
}
