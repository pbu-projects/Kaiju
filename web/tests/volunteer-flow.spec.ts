import { test, expect, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
const detail = "/projects/pantry/pack-a-little-kindness";
const multiDetail = "/projects/neighborhood-pantry/good-food-close-to-home";
const sugarHouse = "neighborhood-sugar-house";
const sugarMorning = "neighborhood-sugar-house-sat-am";

async function chooseLocation(page: Page, name: string) {
  const picker = page.getByRole("combobox", { name: "Choose a location" });
  if ((await picker.getAttribute("aria-expanded")) === "false")
    await picker.click();
  await page
    .getByRole("option")
    .filter({ has: page.getByText(name, { exact: true }) })
    .click();
}

test("home search reaches a matching project with shareable URL state", async ({
  page,
}) => {
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(
    "This is where connection and purpose meet.",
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

test("date dropdown comes first and custom dates survive reloads and removal", async ({
  page,
}) => {
  await page.goto("/projects");
  await expect(page.locator(".date-chips")).toHaveCount(0);
  await page.getByRole("button", { name: /Filters/ }).click();
  const dates = page.getByRole("combobox", { name: "Date", exact: true });
  await expect(page.locator(".filter-panel select").first()).toHaveAttribute(
    "aria-label",
    "Date",
  );
  expect(await dates.locator("option").allTextContents()).toEqual([
    "Any time",
    "Today · Dec 2",
    "This weekend · Dec 5–6",
    "Date Range",
    "Custom Date",
  ]);
  await dates.selectOption("today");
  await expect(page).toHaveURL(/date=today/);
  await expect(page.locator("article.project-card")).toHaveCount(1);
  await expect(
    page.getByRole("heading", { name: "Share a little warmth", exact: true }),
  ).toBeVisible();
  await dates.selectOption("weekend");
  await expect(
    page
      .locator("article.project-card")
      .filter({ hasText: "Share a little warmth" }),
  ).toContainText("Sat, Dec 5");
  await dates.selectOption("custom");
  await page.getByLabel("Choose a date", { exact: true }).fill("2026-12-06");
  await page.getByRole("button", { name: "Apply dates", exact: true }).click();
  await expect(page).toHaveURL(
    (url) =>
      url.searchParams.get("date") === "custom" &&
      url.searchParams.get("customDate") === "2026-12-06",
  );
  await expect(
    page.getByRole("button", { name: "Apply dates", exact: true }),
  ).toBeFocused();
  await expect(page.locator("article.project-card")).toHaveCount(2);
  for (const card of await page.locator("article.project-card").all())
    await expect(card).toContainText("Sun, Dec 6");
  await page.reload();
  await expect(dates).toHaveValue("custom");
  await expect(page.getByLabel("Choose a date", { exact: true })).toHaveValue(
    "2026-12-06",
  );
  await expect(page.locator("article.project-card")).toHaveCount(2);
  await page
    .getByRole("button", { name: "Remove Dec 6, 2026 filter", exact: true })
    .click();
  await expect(page).toHaveURL(
    (url) =>
      !url.searchParams.has("date") && !url.searchParams.has("customDate"),
  );
  await expect(dates).toHaveValue("any");
  await expect(page.getByLabel("Choose a date", { exact: true })).toHaveCount(
    0,
  );
  await expect(page.locator("article.project-card")).toHaveCount(5);
});

test("date ranges validate their order and include both boundary dates", async ({
  page,
}) => {
  const browserErrors: string[] = [];
  page.on("pageerror", (error) => browserErrors.push(error.message));
  await page.goto("/projects?category=Food+%26+Shelter&radius=50&sort=date");
  await page.getByRole("button", { name: /Filters/ }).click();
  await page
    .getByRole("combobox", { name: "Date", exact: true })
    .selectOption("range");
  await page.getByLabel("Start date", { exact: true }).fill("2026-12-06");
  await page.getByLabel("End date", { exact: true }).fill("2026-12-05");
  await page.getByRole("button", { name: "Apply dates", exact: true }).click();
  await expect(
    page.locator(".date-filter-fields").getByRole("alert"),
  ).toHaveText("End date must be on or after start date.");
  await expect(page.getByLabel("End date", { exact: true })).toBeFocused();
  await expect(page).toHaveURL(
    (url) =>
      !url.searchParams.has("startDate") && !url.searchParams.has("endDate"),
  );
  await page.getByLabel("End date", { exact: true }).fill("2026-12-06");
  await page.getByRole("button", { name: "Apply dates", exact: true }).click();
  await expect(page.locator("article.project-card")).toHaveCount(2);
  await page.getByLabel("Start date", { exact: true }).fill("2026-12-02");
  await page.getByLabel("End date", { exact: true }).fill("2026-12-05");
  await page.getByRole("button", { name: "Apply dates", exact: true }).click();
  await expect(page).toHaveURL(
    (url) =>
      url.searchParams.get("startDate") === "2026-12-02" &&
      url.searchParams.get("endDate") === "2026-12-05" &&
      url.searchParams.get("category") === "Food & Shelter" &&
      url.searchParams.get("radius") === "50" &&
      url.searchParams.get("sort") === "date",
  );
  await expect(page.locator("article.project-card")).toHaveCount(3);
  await expect(
    page
      .locator("article.project-card")
      .filter({ hasText: "Share a little warmth" }),
  ).toContainText("Wed, Dec 2");
  await expect(
    page
      .locator("article.project-card")
      .filter({ hasText: "Pack a little kindness" }),
  ).toContainText("Sat, Dec 5");
  await page.reload();
  await expect(page.getByLabel("Start date", { exact: true })).toHaveValue(
    "2026-12-02",
  );
  await expect(page.getByLabel("End date", { exact: true })).toHaveValue(
    "2026-12-05",
  );
  await page
    .getByRole("button", { name: "Clear filters", exact: true })
    .click();
  await expect(page).toHaveURL((url) =>
    ["date", "startDate", "endDate", "customDate", "category"].every(
      (key) => !url.searchParams.has(key),
    ),
  );
  await expect(page.locator("article.project-card")).toHaveCount(5);
  expect(browserErrors).toEqual([]);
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
  await expect(
    page.getByRole("radio", { name: /\b12 more needed$/ }),
  ).toBeVisible();
  await page.getByRole("link", { name: "Sign me up!" }).click();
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
  await expect(
    page.getByRole("radio", { name: /\b10 more needed$/ }),
  ).toBeVisible();
  await page.getByRole("link", { name: "Sign me up!" }).click();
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
  await expect(page.getByText("Cancelled", { exact: true })).toBeVisible();
  await page.goto(detail);
  await expect(
    page.getByRole("radio", { name: /\b12 more needed$/ }),
  ).toBeVisible();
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
  await page
    .getByRole("button", { name: "Save my signup", exact: true })
    .click();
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

test("changing project location shows its own times and preserves the selection on reload", async ({
  page,
}) => {
  await page.goto(multiDetail);
  const picker = page.getByRole("combobox", { name: /Choose a location/ });
  await expect(picker).toContainText("Downtown Pantry");
  await expect(picker).toContainText("240 S 400 West");
  await expect(page.locator(".booking-panel .booking-location")).toHaveCount(0);
  await expect(page.getByRole("radio").nth(2)).toBeDisabled();
  await picker.click();
  await expect(page.getByRole("option")).toHaveCount(3);
  await expect(page.getByRole("option").nth(2)).toContainText(
    "2800 W 3500 South",
  );
  await chooseLocation(page, "Westside Pantry");
  await expect(page).toHaveURL(
    (url) => url.searchParams.get("locationId") === "neighborhood-westside",
  );
  await expect(page.locator(".meeting-location")).toContainText(
    "2800 W 3500 South",
  );
  await expect(page.getByRole("radio").first()).toHaveValue(
    "neighborhood-westside-sat",
  );
  await chooseLocation(page, "Sugar House Pantry");
  await expect(page).toHaveURL(
    (url) => url.searchParams.get("locationId") === sugarHouse,
  );
  await expect(page.locator(".meeting-location")).toContainText(
    "2200 S 1100 East",
  );
  await expect(page.getByRole("radio")).toHaveCount(3);
  expect(
    await page
      .getByRole("radio")
      .evaluateAll((inputs) =>
        inputs.map((input) => (input as HTMLInputElement).value),
      ),
  ).toEqual([
    sugarMorning,
    "neighborhood-sugar-house-sat-pm",
    "neighborhood-sugar-house-sun",
  ]);
  await page.getByRole("radio").nth(1).check();
  await expect(page).toHaveURL(
    (url) =>
      url.searchParams.get("shiftId") === "neighborhood-sugar-house-sat-pm",
  );
  await expect(page.getByRole("radio").nth(1)).toBeFocused();
  await page.reload();
  await expect(picker).toContainText("Sugar House Pantry");
  await expect(picker).toContainText("2200 S 1100 East");
  await expect(page.getByRole("radio").nth(1)).toBeChecked();
  await expect(
    page.getByRole("link", { name: "Sign me up!", exact: true }),
  ).toHaveAttribute(
    "href",
    /locationId=neighborhood-sugar-house&shiftId=neighborhood-sugar-house-sat-pm/,
  );
});

test("location dropdown supports keyboard selection and dismissal", async ({
  page,
}) => {
  await page.goto(multiDetail);
  const picker = page.getByRole("combobox", { name: "Choose a location" });
  await picker.focus();
  await picker.press("ArrowDown");
  await expect(picker).toHaveAttribute("aria-expanded", "true");
  await expect(page.getByRole("option").first()).toHaveAttribute(
    "aria-selected",
    "true",
  );
  await picker.press("End");
  await expect(page.getByRole("option").last()).toHaveAttribute(
    "data-active",
    "true",
  );
  await picker.press("Escape");
  await expect(picker).toHaveAttribute("aria-expanded", "false");
  await expect(picker).toContainText("Downtown Pantry");
  await expect(picker).toBeFocused();
  await picker.press("s");
  await expect(page.getByRole("option").nth(1)).toHaveAttribute(
    "data-active",
    "true",
  );
  await picker.press("Enter");
  await expect(page).toHaveURL(
    (url) => url.searchParams.get("locationId") === sugarHouse,
  );
  await expect(picker).toContainText("2200 S 1100 East");
  await expect(picker).toBeFocused();
  await picker.click();
  await page.getByRole("heading", { level: 1 }).click();
  await expect(picker).toHaveAttribute("aria-expanded", "false");
  await picker.focus();
  await picker.press("ArrowDown");
  await picker.press("End");
  await picker.press("Tab");
  await expect(page).toHaveURL(
    (url) => url.searchParams.get("locationId") === "neighborhood-westside",
  );
  await expect(picker).toHaveAttribute("aria-expanded", "false");
  await expect(page.getByRole("radio").first()).toBeFocused();
});

test("signup and cancellation keep the selected venue and its availability separate", async ({
  page,
}) => {
  await page.goto(
    `${multiDetail}?locationId=${sugarHouse}&shiftId=${sugarMorning}`,
  );
  await expect(
    page.getByRole("radio", { name: /\b6 more needed$/ }),
  ).toBeVisible();
  await page.getByRole("link", { name: "Sign me up!", exact: true }).click();
  await expect(page.locator(".signup-summary")).toContainText(
    "Sugar House Pantry",
  );
  await expect(page.locator(".signup-summary")).toContainText(
    "2200 S 1100 East",
  );
  await page.getByRole("textbox", { name: "Your name" }).fill("Test Volunteer");
  await page
    .getByRole("textbox", { name: "Email address" })
    .fill("volunteer@example.test");
  await page.getByRole("spinbutton").fill("2");
  await page.getByRole("checkbox").check();
  await page
    .getByRole("button", { name: "Save my signup", exact: true })
    .click();
  await expect(
    page.getByRole("heading", { name: "Your signup is saved.", exact: true }),
  ).toBeVisible();
  await expect(page.locator(".confirmation-summary")).toContainText(
    "Sugar House Pantry",
  );
  await expect(page.locator(".confirmation-summary")).toContainText(
    "2200 S 1100 East",
  );
  await page.goto("/dashboard");
  await page.reload();
  await expect(page.locator(".plan-card")).toContainText("Sugar House Pantry");
  await expect(page.locator(".plan-card h2 a")).toHaveAttribute(
    "href",
    new RegExp(`locationId=${sugarHouse}&shiftId=${sugarMorning}`),
  );
  await page.locator(".plan-card h2 a").click();
  await expect(
    page.getByRole("radio", { name: /\b4 more needed$/ }),
  ).toBeVisible();
  await chooseLocation(page, "Downtown Pantry");
  await expect(
    page.locator(".occurrence").first().getByRole("radio"),
  ).toHaveAccessibleName(/\b12 more needed$/);
  await page.goto("/dashboard");
  await page
    .getByRole("button", { name: "Cancel signup", exact: true })
    .click();
  await page.goto(
    `${multiDetail}?locationId=${sugarHouse}&shiftId=${sugarMorning}`,
  );
  await expect(
    page.getByRole("radio", { name: /\b6 more needed$/ }),
  ).toBeVisible();
});

test("signup rejects a time that belongs to a different project location", async ({
  page,
}) => {
  await page.goto(
    `${multiDetail}/signup?locationId=${sugarHouse}&shiftId=neighborhood-downtown-sat-am`,
  );
  await expect(
    page.getByRole("heading", { name: "We couldn’t find that page." }),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: "Save my signup", exact: true }),
  ).toHaveCount(0);
});

test("searching for a venue opens that location on the project", async ({
  page,
}) => {
  await page.goto("/projects?q=Sugar+House");
  const card = page.locator("article.project-card");
  await expect(card).toHaveCount(1);
  await expect(card).toContainText("3 locations");
  await expect(card).toContainText("Sugar House Pantry");
  await card
    .getByRole("heading", { name: "Good food, close to home", exact: true })
    .getByRole("link")
    .click();
  await expect(
    page.getByRole("combobox", { name: /Choose a location/ }),
  ).toContainText("Sugar House Pantry");
  await expect(page.locator(".meeting-location")).toContainText(
    "2200 S 1100 East",
  );
});

test("More times reveals a half-card preview and preserves later selections", async ({
  page,
}) => {
  await page.goto(
    `${multiDetail}?locationId=${sugarHouse}&shiftId=${sugarMorning}`,
  );
  const more = page.getByRole("button", { name: "More times", exact: true });
  const signup = page.getByRole("link", { name: "Sign me up!", exact: true });
  await expect(page.getByRole("radio")).toHaveCount(3);
  await expect(more).toBeVisible();
  const moreBox = await more.boundingBox();
  const listBox = await page.locator(".time-slot-list").boundingBox();
  const signupBox = await signup.boundingBox();
  if (!moreBox || !listBox || !signupBox)
    throw new Error("Time controls are missing");
  expect(
    Math.abs(moreBox.x + moreBox.width / 2 - listBox.x - listBox.width / 2),
  ).toBeLessThan(1);
  expect(signupBox.y).toBeGreaterThan(moreBox.y + moreBox.height);
  await more.click();
  await expect(page.getByRole("radio")).toHaveCount(6);
  await expect(more).toHaveCount(0);
  const area = page.getByRole("region", { name: "Available project times" });
  await expect(area).toBeFocused();
  const peek = await area.evaluate((element) => {
    const fourth = element.children[3] as HTMLElement;
    return {
      fraction: (element.clientHeight - fourth.offsetTop) / fourth.offsetHeight,
      scrollable: element.scrollHeight > element.clientHeight,
    };
  });
  expect(peek.scrollable).toBe(true);
  expect(peek.fraction).toBeGreaterThan(0.45);
  expect(peek.fraction).toBeLessThan(0.55);
  await area.hover();
  await page.mouse.wheel(0, 600);
  await expect
    .poll(() => area.evaluate((element) => element.scrollTop))
    .toBeGreaterThan(0);
  await page.getByRole("radio").last().check();
  await expect(page).toHaveURL(
    (url) =>
      url.searchParams.get("shiftId") ===
      "neighborhood-sugar-house-sun-evening",
  );
  await page.reload();
  await expect(page.getByRole("radio")).toHaveCount(6);
  await expect(page.getByRole("radio").last()).toBeChecked();
  expect(
    await area.evaluate((element) => {
      const selected = element.querySelector(".chosen") as HTMLElement;
      return (
        selected.offsetTop >= element.scrollTop - 1 &&
        selected.offsetTop + selected.offsetHeight <=
          element.scrollTop + element.clientHeight + 1
      );
    }),
  ).toBe(true);
  await signup.click();
  await expect(page.locator(".signup-summary")).toContainText(
    "Sugar House Pantry",
  );
  await expect(page.locator(".signup-summary")).toContainText(
    /6:30 PM.*8:30 PM/,
  );
  await page
    .getByRole("link", { name: "Back to opportunity", exact: true })
    .click();
  await chooseLocation(page, "Downtown Pantry");
  await expect(page.getByRole("radio")).toHaveCount(3);
  await expect(more).toHaveCount(0);
  await chooseLocation(page, "Sugar House Pantry");
  await expect(page.getByRole("radio")).toHaveCount(3);
  await expect(more).toBeVisible();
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
