export type Contribution = "in-person" | "items" | "remote";
export type Occurrence = {
  id: string;
  start: string;
  end: string;
  capacity: number;
  filled: number;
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
  address: string;
  city: string;
  latitude: number;
  longitude: number;
  minimumAge: number;
  maxGroupSize: number;
  accessible: boolean;
  bring: string;
  timezone: string;
  occurrences: Occurrence[];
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
    address: "210 S Rio Grande Street",
    city: "Salt Lake City, UT",
    latitude: 40.763,
    longitude: -111.905,
    minimumAge: 12,
    maxGroupSize: 6,
    accessible: true,
    bring: "Closed-toe shoes, a water bottle, and a willingness to pitch in.",
    timezone: "America/Denver",
    occurrences: [
      shift("pantry-sat", "2026-12-05", "09:00", "11:00"),
      shift("pantry-sun", "2026-12-06", "10:00", "12:00", 12, 12),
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
    address: "749 E 500 South",
    city: "Salt Lake City, UT",
    latitude: 40.757,
    longitude: -111.868,
    minimumAge: 5,
    maxGroupSize: 10,
    accessible: false,
    bring:
      "Warm layers and gardening gloves if you have them. Tools are provided.",
    timezone: "America/Denver",
    occurrences: [shift("garden-sat", "2026-12-05", "10:00", "12:00", 25, 10)],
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
    address: "1060 S 900 West",
    city: "Salt Lake City, UT",
    latitude: 40.745,
    longitude: -111.919,
    minimumAge: 0,
    maxGroupSize: 12,
    accessible: true,
    bring:
      "Comfortable shoes and a reusable mug. Bags and gloves are provided.",
    timezone: "America/Denver",
    occurrences: [shift("river-sat", "2026-12-05", "08:30", "10:30", 30, 18)],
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
    address: "450 S 400 East",
    city: "Salt Lake City, UT",
    latitude: 40.759,
    longitude: -111.879,
    minimumAge: 0,
    maxGroupSize: 4,
    accessible: true,
    bring:
      "Clean coats, new socks, or blankets. Please do not leave donations outside.",
    timezone: "America/Denver",
    occurrences: [
      shift("warmth-today", "2026-12-02", "18:00", "19:00", 15, 3),
      shift("warmth-sat", "2026-12-05", "11:00", "12:00", 15, 5),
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
    address: "Online introduction",
    city: "From anywhere",
    latitude: 0,
    longitude: 0,
    minimumAge: 16,
    maxGroupSize: 1,
    accessible: true,
    bring: "A quiet space, a phone or microphone, and an internet connection.",
    timezone: "America/Denver",
    occurrences: [shift("reading-sat", "2026-12-05", "13:00", "13:30", 40, 12)],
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
    address: "1600 N Broadway",
    city: "Denver, CO",
    latitude: 39.741,
    longitude: -104.987,
    minimumAge: 16,
    maxGroupSize: 5,
    accessible: true,
    bring: "Closed-toe shoes and a hair tie if needed. Aprons are provided.",
    timezone: "America/Denver",
    occurrences: [shift("denver-sat", "2026-12-05", "10:00", "13:00", 18, 9)],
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
    address: "500 W Center Street",
    city: "Provo, UT",
    latitude: 40.234,
    longitude: -111.667,
    minimumAge: 8,
    maxGroupSize: 8,
    accessible: false,
    bring: "Weather-appropriate layers, sturdy shoes, and water.",
    timezone: "America/Denver",
    occurrences: [shift("provo-sun", "2026-12-06", "09:00", "11:00", 20, 8)],
  },
];

export function findProject(id: string) {
  return projects.find((p) => p.id === id || p.slug === id);
}
export function projectUrl(project: Project) {
  return `/projects/${project.id}/${project.slug}`;
}
export function distanceMiles(
  project: Project,
  location: keyof typeof LOCATIONS,
) {
  if (project.contribution === "remote") return null;
  const origin = LOCATIONS[location];
  const rad = (n: number) => (n * Math.PI) / 180;
  const a =
    Math.sin(rad(project.latitude - origin.latitude) / 2) ** 2 +
    Math.cos(rad(origin.latitude)) *
      Math.cos(rad(project.latitude)) *
      Math.sin(rad(project.longitude - origin.longitude) / 2) ** 2;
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
  return `${f.format(new Date(occurrence.start))}–${f.format(new Date(occurrence.end))} MT`;
}
