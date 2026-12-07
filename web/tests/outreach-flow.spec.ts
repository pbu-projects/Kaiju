import { expect, test, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";

async function openNavigation(page: Page) {
  const toggle = page.getByRole("button", {
    name: "Open navigation",
    exact: true,
  });
  if (await toggle.isVisible()) await toggle.click();
  return page.getByRole("navigation", { name: "Main navigation" });
}

test("anonymous navigation stays public and organizers keep their sign-in intent", async ({
  page,
}) => {
  await page.addInitScript(() => {
    localStorage.setItem(
      "justserve-preview-v1",
      JSON.stringify({
        saved: ["pantry"],
        plans: [
          {
            id: "guest-plan",
            projectId: "pantry",
            occurrenceId: "pantry-sat",
            groupSize: 1,
            status: "active",
          },
        ],
      }),
    );
  });
  await page.goto("/");
  const navigation = await openNavigation(page);
  await expect(
    navigation.getByRole("link", { name: "Saved", exact: true }),
  ).toHaveCount(0);
  await expect(
    navigation.getByRole("link", { name: "My Plans", exact: true }),
  ).toHaveCount(0);
  await navigation
    .getByRole("link", { name: "Find Volunteers", exact: true })
    .click();
  await expect(page).toHaveURL(/\/find-volunteers$/);
  await expect(page.getByRole("heading", { level: 1 })).toContainText(
    "Your cause.",
  );
  if (test.info().project.name === "mobile") {
    await expect(
      page.getByRole("button", { name: "Open navigation", exact: true }),
    ).toHaveAttribute("aria-expanded", "false");
  }
  await expect(
    page.locator('#main-navigation a[aria-current="page"]'),
  ).toHaveText("Find Volunteers");
  await page
    .getByRole("link", { name: "See how it works", exact: true })
    .click();
  await expect(page).toHaveURL(/#how-it-works$/);
  await expect(
    page.getByRole("heading", {
      name: "Your first project starts small.",
      exact: true,
    }),
  ).toBeInViewport();
  for (const action of await page
    .getByRole("link", { name: "Create your first project", exact: true })
    .all()) {
    await expect(action).toHaveAttribute("href", "/sign-in?intent=organize");
  }
  await page
    .getByRole("link", { name: "Create your first project", exact: true })
    .first()
    .click();
  await expect(page).toHaveURL(/\/sign-in\?intent=organize$/);
  await expect(
    page.getByText("Your first project starts with an account.", {
      exact: false,
    }),
  ).toBeVisible();
  await page
    .getByRole("link", { name: "Back to Find Volunteers", exact: true })
    .click();
  await expect(page).toHaveURL(/\/find-volunteers$/);
});

test("inspiration cards open complete guides with useful next steps", async ({
  page,
}) => {
  await page.goto("/");
  const navigation = await openNavigation(page);
  await navigation
    .getByRole("link", { name: "Get Inspired", exact: true })
    .click();
  await expect(page).toHaveURL(/\/get-inspired$/);
  await expect(page.locator(".inspiration-card")).toHaveCount(3);
  await page
    .getByRole("link", {
      name: "Find your team’s next good thing",
      exact: true,
    })
    .click();
  await expect(page).toHaveURL(/\/get-inspired\/a-team-day-with-purpose$/);
  await expect(
    page.locator('#main-navigation a[aria-current="page"]'),
  ).toHaveText("Get Inspired");
  await page.locator(".article-back").click();
  const guides = [
    {
      slug: "your-first-hour",
      title: "Your first hour can make a difference.",
      action: "Find your first opportunity",
      destination: "/projects",
    },
    {
      slug: "service-as-a-family",
      title: "Make service a family tradition.",
      action: "Explore opportunities together",
      destination: "/projects?group=2",
    },
    {
      slug: "a-team-day-with-purpose",
      title: "Give your next team day a little more purpose.",
      action: "Plan a project for your community",
      destination: "/find-volunteers",
    },
  ];
  for (const guide of guides) {
    await page
      .locator(".inspiration-card")
      .filter({
        has: page.getByRole("heading", { name: guide.title, exact: true }),
      })
      .getByRole("link")
      .click();
    await expect(page).toHaveURL(new RegExp(`/get-inspired/${guide.slug}$`));
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(
      guide.title,
    );
    await expect(page.locator(".article-prose section")).toHaveCount(4);
    await page.getByRole("link", { name: guide.action, exact: true }).click();
    await expect(page).toHaveURL(
      (url) => `${url.pathname}${url.search}` === guide.destination,
    );
    await page.goto("/get-inspired");
  }
});

test("organizer and inspiration pages are accessible and fit the viewport", async ({
  page,
}) => {
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  for (const route of [
    "/find-volunteers",
    "/get-inspired",
    "/get-inspired/your-first-hour",
    "/get-inspired/service-as-a-family",
    "/get-inspired/a-team-day-with-purpose",
  ]) {
    await page.goto(route);
    await expect(page.getByRole("heading", { level: 1 })).toHaveCount(1);
    await page.evaluate(() => document.fonts.ready);
    // Bring lazy images into view and wait for real loading, rather than racing
    // an immediate complete/naturalWidth read on slower mobile CI runs.
    for (const image of await page.locator("main img").all()) {
      await image.scrollIntoViewIfNeeded();
      await expect(image).toHaveJSProperty("complete", true);
      await expect
        .poll(() =>
          image.evaluate((element) => (element as HTMLImageElement).naturalWidth),
        )
        .toBeGreaterThan(0);
    }
    const results = await new AxeBuilder({ page })
      .withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"])
      .analyze();
    expect(
      results.violations,
      `${route}: ${JSON.stringify(results.violations.map((v) => ({ id: v.id, nodes: v.nodes.map((n) => n.target) })))}`,
    ).toEqual([]);
    expect(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= window.innerWidth + 1,
      ),
      route,
    ).toBe(true);
  }
  expect(errors).toEqual([]);
});

test("new public pages and guides remain readable without JavaScript", async ({
  browser,
}) => {
  const context = await browser.newContext({ javaScriptEnabled: false });
  const page = await context.newPage();
  await page.goto("/find-volunteers");
  await expect(page.getByRole("heading", { level: 1 })).toContainText(
    "Your cause.",
  );
  await page
    .getByRole("link", { name: "Create your first project", exact: true })
    .first()
    .click();
  await expect(page).toHaveURL(/\/sign-in\?intent=organize$/);
  await page.goto("/get-inspired");
  await page.locator(".inspiration-card").first().getByRole("link").click();
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(
    "Your first hour can make a difference.",
  );
  await context.close();
});
