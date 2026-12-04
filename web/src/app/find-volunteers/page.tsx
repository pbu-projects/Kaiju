import type { Metadata } from "next";
import Link from "next/link";
import {
  ArrowRight,
  CalendarDays,
  MapPin,
  UsersRound,
  Check,
} from "lucide-react";

export const metadata: Metadata = {
  title: "Find volunteers for your project",
  description:
    "Bring your community together. Learn how to shape a service project and invite volunteers to help.",
};

const startProject = "/sign-in?intent=organize";
const steps = [
  {
    number: "01",
    title: "Tell your story",
    text: "What does your community need? Describe the difference volunteers can make and the work they’ll do.",
  },
  {
    number: "02",
    title: "Make a plan",
    text: "Choose your locations and times. Be clear about how many helping hands you need and what to bring.",
  },
  {
    number: "03",
    title: "Invite a little good",
    text: "Give people a clear next step. Share your project and help volunteers feel ready to show up.",
  },
];

export default function FindVolunteersPage() {
  return (
    <main id="main-content" className="outreach-page">
      <section
        className="content-width outreach-hero"
        aria-labelledby="organizer-heading"
      >
        <div className="outreach-hero-copy">
          <p className="eyebrow">For organizers</p>
          <h1 id="organizer-heading">
            Your cause.
            <br />
            Their time.
            <br />
            <span>A little more good.</span>
          </h1>
          <p>
            There are people who want to help. Let’s give them a place to start.
            Bring your neighbors together around the work that matters to you.
          </p>
          <Link className="button" href={startProject}>
            Create your first project{" "}
            <ArrowRight size={18} aria-hidden="true" />
          </Link>
          <Link className="text-link outreach-secondary" href="#how-it-works">
            See how it works
          </Link>
        </div>
        <figure className="outreach-hero-image">
          <img
            src="/images/service-yardwork.png"
            alt="Neighbors smiling and working together in a garden"
            width={1536}
            height={1024}
            fetchPriority="high"
          />
          <figcaption>
            <UsersRound size={21} aria-hidden="true" />
            <span>
              Good things happen
              <br />
              <strong>when people come together.</strong>
            </span>
          </figcaption>
        </figure>
      </section>

      <section
        className="outreach-benefits"
        aria-labelledby="organizer-benefits"
      >
        <div className="content-width">
          <div className="outreach-section-heading">
            <p className="eyebrow">A place for your purpose</p>
            <h2 id="organizer-benefits">Make it easy to say, “I’m in.”</h2>
            <p>
              A clear project helps the right people find their way to your
              cause.
            </p>
          </div>
          <div className="outreach-benefit-grid">
            <article>
              <span className="outreach-icon">
                <UsersRound size={25} aria-hidden="true" />
              </span>
              <h3>Welcome willing hands</h3>
              <p>
                Help individuals, families, and groups see how they can
                contribute. Include the skills, ages, and group sizes that fit
                your project.
              </p>
            </article>
            <article>
              <span className="outreach-icon">
                <MapPin size={25} aria-hidden="true" />
              </span>
              <h3>Meet people where they are</h3>
              <p>
                One neighborhood or several locations—make the meeting place and
                accessibility details easy to find.
              </p>
            </article>
            <article>
              <span className="outreach-icon">
                <CalendarDays size={25} aria-hidden="true" />
              </span>
              <h3>Make time for your mission</h3>
              <p>
                Offer clear times and explain the commitment, so volunteers can
                find a way to help that fits their lives.
              </p>
            </article>
          </div>
        </div>
      </section>

      <section
        id="how-it-works"
        className="content-width outreach-section"
        aria-labelledby="organizer-steps"
      >
        <div className="outreach-section-heading">
          <p className="eyebrow">From a good idea to a good day</p>
          <h2 id="organizer-steps">Your first project starts small.</h2>
          <p>
            You know the need. Start with a simple plan for how people can help.
          </p>
        </div>
        <ol className="organizer-steps">
          {steps.map((step) => (
            <li key={step.number}>
              <span className="organizer-step-number" aria-hidden="true">
                {step.number}
              </span>
              <h3>{step.title}</h3>
              <p>{step.text}</p>
            </li>
          ))}
        </ol>
      </section>

      <section
        className="content-width organizer-readiness"
        aria-labelledby="organizer-ready"
      >
        <div>
          <p className="eyebrow">A little preparation goes a long way</p>
          <h2 id="organizer-ready">Have a few details handy.</h2>
          <p>
            Give volunteers the confidence to show up and make a difference.
          </p>
        </div>
        <ul>
          {[
            "Your organization’s name and purpose",
            "What volunteers will do and who can take part",
            "Locations, dates, times, and how many people you need",
            "What to bring and where to meet",
          ].map((item) => (
            <li key={item}>
              <Check size={19} aria-hidden="true" />
              <span>{item}</span>
            </li>
          ))}
        </ul>
      </section>

      <section
        className="content-width outreach-invitation"
        aria-labelledby="organizer-invitation"
      >
        <p className="eyebrow">Your community is full of possibility</p>
        <h2 id="organizer-invitation">
          Let’s turn “someone should”
          <br />
          into “we can.”
        </h2>
        <p>Give a good idea a place to grow.</p>
        <Link className="button" href={startProject}>
          Create your first project <ArrowRight size={18} aria-hidden="true" />
        </Link>
      </section>
    </main>
  );
}
