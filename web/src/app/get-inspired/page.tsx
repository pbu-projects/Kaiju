import type { Metadata } from "next";
import Link from "next/link";
import { ArrowRight } from "lucide-react";
import { inspirationGuides } from "@/lib/inspiration";

export const metadata: Metadata = {
  title: "Get inspired to serve",
  description:
    "A few ideas for making a difference, from your first volunteer shift to serving with family and friends.",
};

export default function GetInspiredPage() {
  return (
    <main id="main-content" className="outreach-page inspiration-page">
      <section
        className="content-width inspiration-intro"
        aria-labelledby="inspiration-heading"
      >
        <p className="eyebrow">Good starts with an idea</p>
        <h1 id="inspiration-heading">
          Small acts.
          <br />
          <span>So many possibilities.</span>
        </h1>
        <p>
          You don’t have to change the whole world to make someone’s day. Find a
          little inspiration for your next good thing.
        </p>
      </section>
      <section
        className="content-width inspiration-feature"
        aria-labelledby="featured-guide"
      >
        <img
          src="/images/service-yardwork.png"
          alt="Neighbors connecting while planting and caring for a garden"
          width={1536}
          height={1024}
          fetchPriority="high"
        />
        <div>
          <p className="eyebrow">Better when we do it together</p>
          <h2 id="featured-guide">
            More hands.
            <br />
            More connection.
          </h2>
          <p>
            Turn your next team day into something that matters to your
            community. Start with a shared purpose and a simple plan.
          </p>
          <Link
            className="text-link"
            href="/get-inspired/a-team-day-with-purpose"
          >
            Find your team’s next good thing{" "}
            <ArrowRight size={18} aria-hidden="true" />
          </Link>
        </div>
      </section>
      <section
        className="content-width outreach-section"
        aria-labelledby="guides-heading"
      >
        <div className="outreach-section-heading">
          <p className="eyebrow">A little nudge to get started</p>
          <h2 id="guides-heading">Find what speaks to you.</h2>
          <p>Practical ideas for making room for service in everyday life.</p>
        </div>
        <div className="inspiration-grid">
          {inspirationGuides.map((guide) => (
            <article className="inspiration-card" key={guide.slug}>
              <Link href={`/get-inspired/${guide.slug}`}>
                <img
                  src={guide.image}
                  alt={guide.imageAlt}
                  width={700}
                  height={450}
                  loading="lazy"
                />
                <div>
                  <p className="eyebrow">{guide.category}</p>
                  <h3>{guide.title}</h3>
                  <p>{guide.summary}</p>
                  <span className="inspiration-read">
                    Read the guide <ArrowRight size={17} aria-hidden="true" />
                  </span>
                </div>
              </Link>
            </article>
          ))}
        </div>
      </section>
      <section
        className="content-width outreach-invitation"
        aria-labelledby="inspiration-invitation"
      >
        <p className="eyebrow">Make a little room for good</p>
        <h2 id="inspiration-invitation">Inspired? Let’s make it happen.</h2>
        <p>Find an opportunity that fits your time, your interests, and you.</p>
        <Link className="button" href="/projects">
          Find an opportunity <ArrowRight size={18} aria-hidden="true" />
        </Link>
      </section>
    </main>
  );
}
