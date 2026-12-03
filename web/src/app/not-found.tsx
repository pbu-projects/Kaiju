import Link from "next/link";
export default function NotFound() {
  return (
    <main id="main-content" className="content-width empty-state">
      <p className="eyebrow">A little off the beaten path</p>
      <h1>We couldn’t find that page.</h1>
      <p>The link may have changed. There are still good things to discover.</p>
      <Link className="button" href="/projects">
        Explore opportunities
      </Link>
    </main>
  );
}
