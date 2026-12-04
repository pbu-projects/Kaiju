import { notFound, permanentRedirect } from "next/navigation";
import type { Metadata } from "next";
import { findProject, findProjectOccurrence, projectUrl } from "@/lib/projects";
import { ProjectDetail } from "@/components/project-detail";
type Props = {
  params: Promise<{ id: string; slug: string }>;
  searchParams: Promise<{ locationId?: string; shiftId?: string }>;
};
export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const p = findProject((await params).id);
  return {
    title: p?.title || "Opportunity not found",
    description: p?.description,
  };
}
export default async function Page({ params, searchParams }: Props) {
  const { id, slug } = await params;
  const p = findProject(id);
  if (!p) notFound();
  const { locationId, shiftId } = await searchParams;
  const selected = findProjectOccurrence(p, shiftId);
  if (locationId && !p.locations.some((l) => l.id === locationId)) notFound();
  if (shiftId && !selected) notFound();
  if (locationId && selected && selected.location.id !== locationId) notFound();
  if (slug !== p.slug)
    permanentRedirect(projectUrl(p, { locationId, occurrenceId: shiftId }));
  return (
    <ProjectDetail
      key={p.id}
      project={p}
      initialLocationId={locationId}
      initialOccurrenceId={shiftId}
    />
  );
}
