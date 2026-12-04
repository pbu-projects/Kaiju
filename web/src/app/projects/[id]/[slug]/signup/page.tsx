import { notFound } from "next/navigation";
import type { Metadata } from "next";
import { findProject, findProjectOccurrence } from "@/lib/projects";
import { Signup } from "@/components/signup";
export const metadata: Metadata = { title: "Save your signup" };
export default async function Page({
  params,
  searchParams,
}: {
  params: Promise<{ id: string; slug: string }>;
  searchParams: Promise<{ locationId?: string; shiftId?: string }>;
}) {
  const p = findProject((await params).id);
  if (!p) notFound();
  const { locationId, shiftId } = await searchParams;
  const selected = findProjectOccurrence(p, shiftId);
  if (!selected || (locationId && selected.location.id !== locationId))
    notFound();
  return (
    <Signup
      project={p}
      location={selected.location}
      occurrence={selected.occurrence}
    />
  );
}
