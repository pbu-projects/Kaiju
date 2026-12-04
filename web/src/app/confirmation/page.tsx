import type { Metadata } from "next";
import { Confirmation } from "@/components/signup";
export const metadata: Metadata = { title: "Signup saved" };
export const dynamic = "force-dynamic";
export default function Page() {
  return <Confirmation />;
}
