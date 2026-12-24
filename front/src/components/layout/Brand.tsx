import Link from 'next/link';
import { Sparkles } from 'lucide-react';

export function Brand({
  href = '/console/apps',
  subtitle = '应用工坊',
  size = 'md',
}: {
  href?: string;
  subtitle?: string;
  size?: 'md' | 'lg';
}) {
  return (
    <Link href={href} className={`brand brand-${size}`} aria-label="HH Coder 应用工坊">
      <span className="brand-mark" aria-hidden="true">
        <Sparkles size={size === 'lg' ? 20 : 16} />
      </span>
      <span className="brand-text">
        <span className="brand-name">HH Coder</span>
        <span className="brand-sub">{subtitle}</span>
      </span>
    </Link>
  );
}
