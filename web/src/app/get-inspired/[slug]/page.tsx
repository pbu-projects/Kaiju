import type { Metadata } from "next";
import { notFound } from "next/navigation";
import Link from "next/link";
import { ArrowLeft, ArrowRight } from "lucide-react";
import { findInspirationGuide, inspirationGuides } from "@/lib/inspiration";

type Props = { params: Promise<{ slug: string }> };
export function generateStaticParams() {
  return inspirationGuides.map(({ slug }) => ({ slug }));
}
export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const guide = findInspirationGuide((await params).slug);
  return {
    title: guide?.title || "Guide not found",
    description: guide?.summary,
  };
}
export default async function InspirationGuidePage({ params }: Props) {
  const guide = findInspirationGuide((await params).slug);
  if (!guide) notFound();
  return (
    <main id="main-content" className="content-width inspiration-article">
      <Link className="text-link article-back" href="/get-inspired">
        <ArrowLeft size={17} aria-hidden="true" />
        Get Inspired
      </Link>
      <article>
        <header>
          <p className="eyebrow">{guide.category}</p>
          <h1>{guide.title}</h1>
          <p className="article-deck">{guide.summary}</p>
        </header>
        <img
          className="article-photo"
          src={guide.image}
          alt={guide.imageAlt}
          width={1200}
          height={650}
          fetchPriority="high"
        />
        <div className="article-prose">
          <p className="article-intro">{guide.intro}</p>
          {guide.sections.map((section) => (
            <section key={section.title}>
              <h2>{section.title}</h2>
              <p>{section.text}</p>
            </section>
          ))}
          <Link className="button" href={guide.href}>
            {guide.action}
            <ArrowRight size={18} aria-hidden="true" />
          </Link>
        </div>
      </article>
    </main>
  );
}
