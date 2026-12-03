import type { Metadata } from "next";
import { SavedPage } from "@/components/personal-pages";
export const metadata: Metadata = { title: "Saved opportunities" };
export default function Page() {
  return <SavedPage />;
}
