import type { Metadata } from 'next';
import { TemplateExperience } from '@/components/app/TemplateExperience';

export const metadata: Metadata = {
  title: '模板体验',
};

export default async function TemplateExperiencePage({ params }: { params: Promise<{ templateId: string }> }) {
  const { templateId } = await params;
  return <TemplateExperience templateId={templateId} />;
}
