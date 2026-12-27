import type { Metadata } from 'next';
import { Workbench } from '@/components/app/Workbench';

export const metadata: Metadata = {
  title: '应用工作台',
};

export default async function AppWorkbenchPage({ params }: { params: Promise<{ appId: string }> }) {
  const { appId } = await params;
  return <Workbench appId={appId} />;
}
