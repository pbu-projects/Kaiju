import type { Metadata } from "next";
import { DiscoveryPage } from "@/components/discovery";
export const metadata: Metadata = { title: "Discover opportunities" };
export const dynamic = "force-dynamic";
export default function Page() {
  return <DiscoveryPage />;
}
