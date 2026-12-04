export type Contribution = "in-person" | "items" | "remote";
export type Occurrence = {
  id: string;
  start: string;
  end: string;
  capacity: number;
  filled: number;
};
export type ProjectLocation = {
  id: string;
  name: string;
  address: string;
  city: string;
  latitude: number;
  longitude: number;
  accessible: boolean;
  timezone: string;
  occurrences: [Occurrence, ...Occurrence[]];
};
export type Project = {
  id: string;
  slug: string;
  title: string;
  organization: string;
  organizerAvatar: string;
  category: string;
  contribution: Contribution;
  image: string;
  color: string;
  description: string;
  minimumAge: number;
  maxGroupSize: number;
  bring: string;
  locations: [ProjectLocation, ...ProjectLocation[]];
};

// A fixed, documented preview calendar keeps screenshots and acceptance checks repeatable.
export const PREVIEW_TODAY = "2026-12-02";
export const LOCATIONS = {
  "Salt Lake City, UT": {
    latitude: 40.7608,
    longitude: -111.891,
    postal: "84101",
  },
  "Provo, UT": { latitude: 40.2338, longitude: -111.6585, postal: "84601" },
  "Denver, CO": { latitude: 39.7392, longitude: -104.9903, postal: "80202" },
} as const;
export const DEFAULT_LOCATION = "Salt Lake City, UT";
export const contributionLabels: Record<Contribution, string> = {
  "in-person": "Come in person",
  items: "Donate items",
  remote: "Help from home",
};
const shift = (
  id: string,
  day: string,
  start: string,
  end: string,
  capacity = 20,
  filled = 8,
): Occurrence => ({
  id,
  start: `${day}T${start}:00-07:00`,
  end: `${day}T${end}:00-07:00`,
  capacity,
  filled,
});

export const projects: Project[] = [
  {
    id: "pantry",
    slug: "pack-a-little-kindness",
    title: "Pack a little kindness",
    organization: "Canyon Community Pantry",
    organizerAvatar: "/images/organizers/pantry.jpg",
    category: "Food & Shelter",
    contribution: "in-person",
    image: "food",
    color: "peach",
    description:
      "A few hours. A table full of good people. Help our neighborhood pantry sort fresh produce and pack grocery boxes for local families. No experience needed—we’ll show you everything when you arrive.",
    minimumAge: 12,
    maxGroupSize: 6,
    bring: "Closed-toe shoes, a water bottle, and a willingness to pitch in.",
    locations: [
      {
        id: "pantry-main",
        name: "Downtown Pantry",
        address: "210 S Rio Grande Street",
        city: "Salt Lake City, UT",
        latitude: 40.763,
        longitude: -111.905,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift("pantry-sat", "2026-12-05", "09:00", "11:00"),
          shift("pantry-sun", "2026-12-06", "10:00", "12:00", 12, 12),
        ],
      },
    ],
  },
  {
    id: "neighborhood-pantry",
    slug: "good-food-close-to-home",
    title: "Good food, close to home",
    organization: "Canyon Community Pantry",
    organizerAvatar: "/images/organizers/pantry.jpg",
    category: "Food & Shelter",
    contribution: "in-person",
    image: "pantry-produce",
    color: "peach",
    description:
      "Help neighbors stock their shelves. Sort fresh produce and pack grocery boxes with a friendly team at one of our three neighborhood pantries. Choose the location and time that work for you, and we’ll show you what to do when you arrive.",
    minimumAge: 8,
    maxGroupSize: 6,
    bring:
      "Closed-toe shoes and a water bottle. Gloves and packing supplies are provided.",
    locations: [
      {
        id: "neighborhood-downtown",
        name: "Downtown Pantry",
        address: "240 S 400 West",
        city: "Salt Lake City, UT",
        latitude: 40.763,
        longitude: -111.902,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift("neighborhood-downtown-sat-am", "2026-12-05", "09:00", "11:00"),
          shift(
            "neighborhood-downtown-sat-pm",
            "2026-12-05",
            "13:00",
            "15:00",
            16,
            4,
          ),
          shift(
            "neighborhood-downtown-sun",
            "2026-12-06",
            "10:00",
            "12:00",
            12,
            12,
          ),
        ],
      },
      {
        id: "neighborhood-sugar-house",
        name: "Sugar House Pantry",
        address: "2200 S 1100 East",
        city: "Salt Lake City, UT",
        latitude: 40.722,
        longitude: -111.86,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift(
            "neighborhood-sugar-house-sat-am",
            "2026-12-05",
            "10:00",
            "12:00",
            15,
            9,
          ),
          shift(
            "neighborhood-sugar-house-sat-pm",
            "2026-12-05",
            "14:00",
            "16:00",
            10,
            2,
          ),
          shift(
            "neighborhood-sugar-house-sun",
            "2026-12-06",
            "11:00",
            "13:00",
            18,
            4,
          ),
          shift(
            "neighborhood-sugar-house-sun-pm",
            "2026-12-06",
            "13:30",
            "15:30",
            16,
            5,
          ),
          shift(
            "neighborhood-sugar-house-sun-late",
            "2026-12-06",
            "16:00",
            "18:00",
            14,
            6,
          ),
          shift(
            "neighborhood-sugar-house-sun-evening",
            "2026-12-06",
            "18:30",
            "20:30",
            12,
            3,
          ),
        ],
      },
      {
        id: "neighborhood-westside",
        name: "Westside Pantry",
        address: "2800 W 3500 South",
        city: "West Valley City, UT",
        latitude: 40.695,
        longitude: -111.96,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift(
            "neighborhood-westside-sat",
            "2026-12-05",
            "08:30",
            "10:30",
            12,
            3,
          ),
          shift(
            "neighborhood-westside-sun-am",
            "2026-12-06",
            "09:00",
            "11:00",
            16,
            5,
          ),
          shift(
            "neighborhood-westside-sun-pm",
            "2026-12-06",
            "13:00",
            "15:00",
            12,
            0,
          ),
        ],
      },
    ],
  },
  {
    id: "garden",
    slug: "grow-something-good",
    title: "Grow something good",
    organization: "The Neighborhood Garden",
    organizerAvatar: "/images/organizers/garden.jpg",
    category: "Environment",
    contribution: "in-person",
    image: "garden",
    color: "sage",
    description:
      "Make room for a greener spring. Join neighbors to prepare garden beds, spread mulch, and plant winter-hardy herbs in our community garden. Choose light planting or more active garden work.",
    minimumAge: 5,
    maxGroupSize: 10,
    bring:
      "Warm layers and gardening gloves if you have them. Tools are provided.",
    locations: [
      {
        id: "garden-main",
        name: "The Neighborhood Garden",
        address: "749 E 500 South",
        city: "Salt Lake City, UT",
        latitude: 40.757,
        longitude: -111.868,
        accessible: false,
        timezone: "America/Denver",
        occurrences: [
          shift("garden-sat", "2026-12-05", "10:00", "12:00", 25, 10),
        ],
      },
    ],
  },
  {
    id: "river",
    slug: "a-cleaner-river-together",
    title: "A cleaner river, together",
    organization: "Jordan River Neighbors",
    organizerAvatar: "/images/organizers/river.jpg",
    category: "Environment",
    contribution: "in-person",
    image: "nature",
    color: "lavender",
    description:
      "Spend a morning beside the river with people who care about it. We’ll pick up litter along an easy section of trail and finish with hot chocolate. Families and groups are welcome.",
    minimumAge: 0,
    maxGroupSize: 12,
    bring:
      "Comfortable shoes and a reusable mug. Bags and gloves are provided.",
    locations: [
      {
        id: "river-main",
        name: "Jordan River Trail",
        address: "1060 S 900 West",
        city: "Salt Lake City, UT",
        latitude: 40.745,
        longitude: -111.919,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift("river-sat", "2026-12-05", "08:30", "10:30", 30, 18),
        ],
      },
    ],
  },
  {
    id: "warmth",
    slug: "share-a-little-warmth",
    title: "Share a little warmth",
    organization: "A Place for Everyone",
    organizerAvatar: "/images/organizers/warmth.jpg",
    category: "Food & Shelter",
    contribution: "items",
    image: "community",
    color: "peach",
    description:
      "Help neighbors stay warm this winter. Bring clean adult coats, new socks, or blankets to our neighborhood collection. Select a drop-off time so our small team can welcome you.",
    minimumAge: 0,
    maxGroupSize: 4,
    bring:
      "Clean coats, new socks, or blankets. Please do not leave donations outside.",
    locations: [
      {
        id: "warmth-main",
        name: "Neighborhood Collection Center",
        address: "450 S 400 East",
        city: "Salt Lake City, UT",
        latitude: 40.759,
        longitude: -111.879,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift("warmth-today", "2026-12-02", "18:00", "19:00", 15, 3),
          shift("warmth-sat", "2026-12-05", "11:00", "12:00", 15, 5),
        ],
      },
    ],
  },
  {
    id: "reading",
    slug: "one-story-a-world-of-difference",
    title: "One story. A world of difference.",
    organization: "Open Book Neighbors",
    organizerAvatar: "/images/organizers/reading.jpg",
    category: "Education",
    contribution: "remote",
    image: "garden",
    color: "lavender",
    description:
      "Record a short read-aloud for children learning English. We’ll send you an approved story and a simple recording guide. Join our online introduction to get started from home.",
    minimumAge: 16,
    maxGroupSize: 1,
    bring: "A quiet space, a phone or microphone, and an internet connection.",
    locations: [
      {
        id: "reading-main",
        name: "Online introduction",
        address: "Online introduction",
        city: "From anywhere",
        latitude: 0,
        longitude: 0,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift("reading-sat", "2026-12-05", "13:00", "13:30", 40, 12),
        ],
      },
    ],
  },
  {
    id: "denver",
    slug: "good-food-good-company",
    title: "Good food. Good company.",
    organization: "Denver Community Table",
    organizerAvatar: "/images/organizers/denver.jpg",
    category: "Food & Shelter",
    contribution: "in-person",
    image: "food",
    color: "sage",
    description:
      "Help prepare and serve a welcoming community lunch. There’s a job for everyone, from setting tables to chopping vegetables. Our kitchen lead will get you settled in.",
    minimumAge: 16,
    maxGroupSize: 5,
    bring: "Closed-toe shoes and a hair tie if needed. Aprons are provided.",
    locations: [
      {
        id: "denver-main",
        name: "Denver Community Table",
        address: "1600 N Broadway",
        city: "Denver, CO",
        latitude: 39.741,
        longitude: -104.987,
        accessible: true,
        timezone: "America/Denver",
        occurrences: [
          shift("denver-sat", "2026-12-05", "10:00", "13:00", 18, 9),
        ],
      },
    ],
  },
  {
    id: "provo",
    slug: "make-the-trail-a-little-brighter",
    title: "Make the trail a little brighter",
    organization: "Provo Trail Collective",
    organizerAvatar: "/images/organizers/provo.jpg",
    category: "Environment",
    contribution: "in-person",
    image: "nature",
    color: "sage",
    description:
      "Join a friendly morning trail cleanup along the Provo River. We’ll split into small groups, collect litter, and enjoy the fresh air together.",
    minimumAge: 8,
    maxGroupSize: 8,
    bring: "Weather-appropriate layers, sturdy shoes, and water.",
    locations: [
      {
        id: "provo-main",
        name: "Provo River Trail",
        address: "500 W Center Street",
        city: "Provo, UT",
        latitude: 40.234,
        longitude: -111.667,
        accessible: false,
        timezone: "America/Denver",
        occurrences: [
          shift("provo-sun", "2026-12-06", "09:00", "11:00", 20, 8),
        ],
      },
    ],
  },
];

export function findProject(id: string) {
  return projects.find((p) => p.id === id || p.slug === id);
}
export function findProjectOccurrence(project: Project, occurrenceId?: string) {
  for (const location of project.locations) {
    const occurrence = location.occurrences.find((o) => o.id === occurrenceId);
    if (occurrence) return { location, occurrence };
  }
}
export function projectSelection(
  project: Project,
  locationId?: string,
  occurrenceId?: string,
) {
  const requested = findProjectOccurrence(project, occurrenceId);
  const location =
    project.locations.find((l) => l.id === locationId) ||
    requested?.location ||
    project.locations.find((l) =>
      l.occurrences.some((o) => o.capacity > o.filled),
    ) ||
    project.locations[0];
  const occurrence =
    location.occurrences.find((o) => o.id === occurrenceId) ||
    location.occurrences.find((o) => o.capacity > o.filled) ||
    location.occurrences[0];
  return { location, occurrence };
}
export function projectUrl(
  project: Project,
  selection: { locationId?: string; occurrenceId?: string } = {},
) {
  const path = `/projects/${project.id}/${project.slug}`;
  const params = new URLSearchParams();
  if (selection.locationId) params.set("locationId", selection.locationId);
  if (selection.occurrenceId) params.set("shiftId", selection.occurrenceId);
  return params.size ? `${path}?${params}` : path;
}
export function distanceMiles(
  venue: ProjectLocation,
  location: keyof typeof LOCATIONS,
) {
  const origin = LOCATIONS[location];
  const rad = (n: number) => (n * Math.PI) / 180;
  const a =
    Math.sin(rad(venue.latitude - origin.latitude) / 2) ** 2 +
    Math.cos(rad(origin.latitude)) *
      Math.cos(rad(venue.latitude)) *
      Math.sin(rad(venue.longitude - origin.longitude) / 2) ** 2;
  return 3958.8 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}
export function dateLabel(occurrence: Occurrence, timezone = "America/Denver") {
  return new Intl.DateTimeFormat("en-US", {
    weekday: "short",
    month: "short",
    day: "numeric",
    timeZone: timezone,
  }).format(new Date(occurrence.start));
}
export function timeLabel(occurrence: Occurrence, timezone = "America/Denver") {
  const f = new Intl.DateTimeFormat("en-US", {
    hour: "numeric",
    minute: "2-digit",
    timeZone: timezone,
  });
  const zone =
    new Intl.DateTimeFormat("en-US", {
      timeZone: timezone,
      timeZoneName: "short",
    })
      .formatToParts(new Date(occurrence.start))
      .find((part) => part.type === "timeZoneName")?.value || timezone;
  return `${f.format(new Date(occurrence.start))}–${f.format(new Date(occurrence.end))} ${zone}`;
}
