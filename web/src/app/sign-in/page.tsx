import Link from "next/link";
import type { Metadata } from "next";

export const metadata: Metadata = { title: "Sign in or sign up" };

export default async function SignInPage({
  searchParams,
}: {
  searchParams: Promise<{ intent?: string }>;
}) {
  const organizer = (await searchParams).intent === "organize";
  return (
    <main id="main-content" className="content-width empty-state">
      <p className="eyebrow">
        {organizer
          ? "Let’s bring your project to life"
          : "Your next good thing starts here"}
      </p>
      <h1>Sign in or sign up.</h1>
      <p>
        {organizer
          ? "Your first project starts with an account. Sign in or sign up to begin your organizer journey."
          : "Find opportunities, save your favorites, and keep your plans in one place."}
      </p>
      <Link className="button" href="/projects">
        Explore opportunities
      </Link>
      {organizer && (
        <p className="sign-in-return">
          <Link className="text-link" href="/find-volunteers">
            Back to Find Volunteers
          </Link>
        </p>
      )}
    </main>
  );
}
