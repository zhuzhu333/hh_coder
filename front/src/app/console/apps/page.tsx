import type { Metadata } from 'next';
import { AppsHome } from '@/components/app/AppsHome';

export const metadata: Metadata = {
  title: '应用工坊',
};

export default function AppsHomePage() {
  return <AppsHome />;
}
