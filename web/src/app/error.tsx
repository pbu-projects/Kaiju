"use client";
export default function ErrorPage({ reset }: { reset: () => void }) {
  return (
    <main id="main-content" className="content-width empty-state">
      <h1>We couldn’t load this just yet.</h1>
      <p>Please try again. Your saved preview plans stay in this browser.</p>
      <button className="button" onClick={reset}>
        Try again
      </button>
    </main>
  );
}
