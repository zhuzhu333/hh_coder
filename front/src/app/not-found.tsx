import Link from 'next/link';
import { ArrowLeft } from 'lucide-react';

export default function NotFound() {
  return (
    <main className="notfound-page">
      <div className="notfound-card">
        <span className="notfound-code">404</span>
        <h1 className="notfound-title">页面不存在</h1>
        <p className="notfound-desc">你访问的页面不存在或已下线。应用工坊已经取代了旧的聊天室入口。</p>
        <Link href="/console/apps" className="btn btn-primary">
          <ArrowLeft size={15} aria-hidden="true" />
          返回应用工坊
        </Link>
      </div>
    </main>
  );
}
