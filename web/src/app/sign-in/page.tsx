import Link from "next/link";
import type { Metadata } from "next";

export const metadata: Metadata = { title: "Sign in or sign up" };

export default function SignInPage() {
  return (
    <main id="main-content" className="content-width empty-state">
      <p className="eyebrow">Your next good thing starts here</p>
      <h1>Sign in or sign up.</h1>
      <p>
        Account access isn’t available in this preview yet. You can still
        explore opportunities and try a guest signup.
      </p>
      <Link className="button" href="/projects">
        Explore opportunities
      </Link>
    </main>
  );
}
