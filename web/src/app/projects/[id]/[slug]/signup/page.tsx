import { notFound } from "next/navigation";
import type { Metadata } from "next";
import { findProject } from "@/lib/projects";
import { Signup } from "@/components/signup";
export const metadata: Metadata = { title: "Save a preview signup" };
export default async function Page({
  params,
  searchParams,
}: {
  params: Promise<{ id: string; slug: string }>;
  searchParams: Promise<{ shiftId?: string }>;
}) {
  const p = findProject((await params).id);
  if (!p) notFound();
  const { shiftId } = await searchParams;
  const shift = p.occurrences.find((o) => o.id === shiftId);
  if (!shift) notFound();
  return <Signup project={p} occurrence={shift} />;
}
