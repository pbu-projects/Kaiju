import type { Metadata } from "next";
import { DashboardPage } from "@/components/personal-pages";
export const metadata: Metadata = { title: "My plans" };
export default function Page() {
  return <DashboardPage />;
}
