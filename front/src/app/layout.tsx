import type { Metadata, Viewport } from 'next';
import '@/styles/global.css';
import { AuthHydrator } from '@/components/auth/AuthHydrator';

export const metadata: Metadata = {
  title: {
    default: 'HH Coder · 应用工坊',
    template: '%s · HH Coder',
  },
  description: 'HH Coder 应用工坊：用一句话构建可运行的应用，实时预览、持续修改与版本回退。',
  icons: { icon: '/favicon.svg' },
};

export const viewport: Viewport = {
  width: 'device-width',
  initialScale: 1,
  themeColor: '#f7f5f0',
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="zh-CN">
      <body>
        <AuthHydrator>{children}</AuthHydrator>
      </body>
    </html>
  );
}
