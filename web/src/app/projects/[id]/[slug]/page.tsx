import { notFound, permanentRedirect } from "next/navigation";
import type { Metadata } from "next";
import { findProject, projectUrl } from "@/lib/projects";
import { ProjectDetail } from "@/components/project-detail";
type Props = {
  params: Promise<{ id: string; slug: string }>;
  searchParams: Promise<{ shiftId?: string }>;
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
  if (slug !== p.slug) permanentRedirect(projectUrl(p));
  return (
    <ProjectDetail
      project={p}
      initialOccurrenceId={(await searchParams).shiftId}
    />
  );
}
