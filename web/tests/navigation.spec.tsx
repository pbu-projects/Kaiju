import { expect, test } from "@playwright/test";
import { renderToStaticMarkup } from "react-dom/server";
import { Header } from "../src/components/shell";

test("the header renders personal navigation only for an authenticated user", async ({
  page,
}) => {
  await page.setContent(renderToStaticMarkup(<Header user={null} />));
  let navigation = page.getByRole("navigation", { name: "Main navigation" });
  await expect(
    navigation.getByRole("link", { name: "Saved", exact: true }),
  ).toHaveCount(0);
  await expect(
    navigation.getByRole("link", { name: "My Plans", exact: true }),
  ).toHaveCount(0);
  await expect(
    navigation.getByRole("link", { name: "Find Volunteers", exact: true }),
  ).toHaveAttribute("href", "/find-volunteers");
  await expect(
    navigation.getByRole("link", { name: "Get Inspired", exact: true }),
  ).toHaveAttribute("href", "/get-inspired");

  await page.setContent(
    renderToStaticMarkup(
      <Header user={{ id: "verified-user", displayName: "Alex" }} />,
    ),
  );
  navigation = page.getByRole("navigation", { name: "Main navigation" });
  await expect(
    navigation.getByRole("link", { name: "Saved", exact: true }),
  ).toHaveAttribute("href", "/saved");
  await expect(
    navigation.getByRole("link", { name: "My Plans", exact: true }),
  ).toHaveAttribute("href", "/dashboard");
  await expect(
    page.getByRole("link", { name: "Account for Alex", exact: true }),
  ).toHaveAttribute("href", "/dashboard");
  await expect(
    page.getByRole("link", { name: /Sign in\/Sign up/ }),
  ).toHaveCount(0);
});
