import { test, expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
const detail = "/projects/pantry/pack-a-little-kindness";

test("home search reaches a matching project with shareable URL state", async ({
  page,
}) => {
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toContainText(
    "Your next",
  );
  if (test.info().project.name === "mobile") {
    await expect(
      page.getByRole("button", { name: "Find opportunities", exact: true }),
    ).toBeInViewport();
  }
  await page.screenshot({
    path: `test-results/home-${test.info().project.name}.png`,
    fullPage: true,
  });
  await page
    .getByRole("textbox", { name: "Search opportunities" })
    .fill("kindness");
  await page
    .getByRole("button", { name: "Find opportunities", exact: true })
    .click();
  await expect(page).toHaveURL(/q=kindness/);
  await expect(
    page.getByRole("heading", { name: "Pack a little kindness", exact: true }),
  ).toBeVisible();
  const card = page.locator("article.project-card").filter({
    has: page.getByRole("heading", {
      name: "Pack a little kindness",
      exact: true,
    }),
  });
  if (test.info().project.name === "desktop") {
    await card.hover();
    await expect(card.getByRole("link")).toHaveCSS(
      "text-decoration-line",
      "underline",
    );
  }
  const box = await card.boundingBox();
  if (!box) throw new Error("Project card is not visible");
  // Open the project from the card's bottom padding, away from its title.
  await card.click({ position: { x: 16, y: box.height - 16 } });
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(
    "Pack a little kindness",
  );
});

test("location, date, group and remote filters change the result set", async ({
  page,
}) => {
  await page.goto("/projects?location=Denver%2C+CO");
  await expect(
    page.getByRole("heading", {
      name: "Good food. Good company.",
      exact: true,
    }),
  ).toBeVisible();
  await expect(
    page.getByRole("heading", { name: "Pack a little kindness", exact: true }),
  ).toHaveCount(0);
  await page.goto("/projects?date=today");
  await expect(page.locator("article.project-card")).toHaveCount(1);
  await expect(
    page.getByRole("heading", { name: "Share a little warmth", exact: true }),
  ).toBeVisible();
  await expect(page.locator("article.project-card")).toContainText(
    "Wed, Dec 2",
  );
  await page.goto("/projects?date=weekend");
  await expect(
    page
      .locator("article.project-card")
      .filter({ hasText: "Share a little warmth" }),
  ).toContainText("Sat, Dec 5");
  await page.goto("/projects?group=12");
  await expect(page.locator("article.project-card")).toHaveCount(1);
  await page.goto("/projects?type=remote");
  await expect(
    page.getByRole("heading", {
      name: "One story. A world of difference.",
      exact: true,
    }),
  ).toBeVisible();
  await expect(
    page.getByText("you can do from home", { exact: false }).first(),
  ).toBeVisible();
});

test("empty search offers a working recovery path", async ({ page }) => {
  await page.goto("/projects?q=no-such-project");
  await expect(
    page.getByRole("heading", { name: "Nothing matches that yet." }),
  ).toBeVisible();
  await page.getByRole("link", { name: "Help from home", exact: true }).click();
  await expect(page.locator("article.project-card")).toHaveCount(1);
});

test("saved opportunities persist across reloads and can be removed", async ({
  page,
}) => {
  await page.goto("/projects");
  await page
    .getByRole("button", { name: "Save Pack a little kindness", exact: true })
    .click();
  await expect(page).toHaveURL(/\/projects$/);
  await expect(
    page.getByRole("button", {
      name: "Unsave Pack a little kindness",
      exact: true,
    }),
  ).toHaveAttribute("aria-pressed", "true");
  await page.goto("/saved");
  await expect(page.locator("article.project-card")).toHaveCount(1);
  await page.reload();
  await expect(page.locator("article.project-card")).toHaveCount(1);
  await page
    .getByRole("button", { name: "Unsave Pack a little kindness", exact: true })
    .click();
  await expect(
    page.getByRole("heading", { name: "Something will speak to you." }),
  ).toBeVisible();
});

test("guest signup persists, prevents duplicates, and cancellation releases capacity", async ({
  page,
}) => {
  await page.goto(detail);
  await expect(page.getByText("12 of 20 places available")).toBeVisible();
  await page.getByRole("link", { name: "Choose this time" }).click();
  await page.getByRole("textbox", { name: "Your name" }).fill("Test Volunteer");
  await page
    .getByRole("textbox", { name: "Email address" })
    .fill("volunteer@example.test");
  await page.getByRole("spinbutton").fill("2");
  await page.getByRole("checkbox").check();
  await page.getByRole("button", { name: "Save my signup" }).click();
  await expect(
    page.getByRole("heading", { name: "Your signup is saved." }),
  ).toBeVisible();
  const stored = await page.evaluate(() =>
    localStorage.getItem("justserve-preview-v1"),
  );
  expect(stored).not.toContain("volunteer@example.test");
  expect(stored).not.toContain("Test Volunteer");
  await page.goto(detail);
  await expect(page.getByText("10 of 20 places available")).toBeVisible();
  await page.getByRole("link", { name: "Choose this time" }).click();
  await page.getByRole("textbox", { name: "Your name" }).fill("Test Volunteer");
  await page
    .getByRole("textbox", { name: "Email address" })
    .fill("volunteer@example.test");
  await page.getByRole("checkbox").check();
  await page.getByRole("button", { name: "Save my signup" }).click();
  await expect(page.getByRole("main").getByRole("alert")).toContainText(
    "already have a signup",
  );
  await page.goto("/dashboard");
  await page.reload();
  await expect(page.getByText("2 people", { exact: false })).toBeVisible();
  await page.getByRole("button", { name: "Cancel signup" }).click();
  await expect(
    page.getByText("Cancelled", { exact: true }),
  ).toBeVisible();
  await page.goto(detail);
  await expect(page.getByText("12 of 20 places available")).toBeVisible();
});

test("a single volunteer can sign up with the default group size after a direct load", async ({
  page,
}) => {
  await page.goto(`${detail}/signup?shiftId=pantry-sat`);
  await page.getByRole("textbox", { name: "Your name" }).fill("Test Volunteer");
  await page
    .getByRole("textbox", { name: "Email address" })
    .fill("volunteer@example.test");
  await page.getByRole("checkbox").check();
  await expect(page.getByRole("spinbutton")).toHaveValue("1");
  await page.getByRole("button", { name: "Save my signup", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "Your signup is saved.", exact: true }),
  ).toBeVisible();
  await page.goto("/dashboard");
  await expect(page.getByText("1 person", { exact: false })).toBeVisible();
});

test("full times are unavailable and group size has a real input bound", async ({
  page,
}) => {
  await page.goto(detail);
  await expect(page.getByRole("radio").nth(1)).toBeDisabled();
  await page.goto(`${detail}/signup?shiftId=pantry-sun`);
  await expect(page.getByRole("main").getByRole("alert")).toContainText(
    "This time is full",
  );
  await expect(
    page.getByRole("button", { name: "Save my signup" }),
  ).toBeDisabled();
  await page.goto(`${detail}/signup?shiftId=pantry-sat`);
  await page.getByRole("spinbutton").fill("7");
  expect(
    await page
      .getByRole("spinbutton")
      .evaluate((input: HTMLInputElement) => input.validity.rangeOverflow),
  ).toBe(true);
});

test("primary screens have no detected WCAG A or AA violations and no horizontal overflow", async ({
  page,
}) => {
  for (const route of [
    "/",
    "/projects",
    detail,
    `${detail}/signup?shiftId=pantry-sat`,
  ]) {
    await page.goto(route);
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await page.evaluate(() => document.fonts.ready);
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
  await page.goto("/projects");
  await page.screenshot({
    path: `test-results/discovery-${test.info().project.name}.png`,
    fullPage: true,
  });
  await page.goto(detail);
  await page.screenshot({
    path: `test-results/detail-${test.info().project.name}.png`,
    fullPage: true,
  });
});

test("public pages render readable opportunity content without JavaScript", async ({
  browser,
}) => {
  const context = await browser.newContext({ javaScriptEnabled: false });
  const page = await context.newPage();
  await page.goto("/projects?q=kindness");
  await expect(
    page.getByRole("heading", { name: "Pack a little kindness", exact: true }),
  ).toBeVisible();
  await page
    .getByRole("heading", { name: "Pack a little kindness", exact: true })
    .getByRole("link")
    .click();
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(
    "Pack a little kindness",
  );
  await context.close();
});

test("missing projects and missing shifts show useful recovery", async ({
  page,
}) => {
  await page.goto("/projects/missing/not-here");
  await expect(
    page.getByRole("heading", { name: "We couldn’t find that page." }),
  ).toBeVisible();
  await page
    .getByRole("link", { name: "Explore opportunities", exact: true })
    .click();
  await expect(page.getByRole("heading", { level: 1 })).toContainText(
    "possibilities",
  );
  await page.goto(`${detail}/signup?shiftId=missing`);
  await expect(
    page.getByRole("heading", { name: "We couldn’t find that page." }),
  ).toBeVisible();
});
