import { forwardRef, type AnchorHTMLAttributes, type ReactNode } from 'react';

interface LinkProps extends Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'href'> {
  href: string | { pathname?: string };
  children?: ReactNode;
  prefetch?: boolean;
  replace?: boolean;
  scroll?: boolean;
}

/** Minimal `next/link` test double that renders a plain anchor. */
const Link = forwardRef<HTMLAnchorElement, LinkProps>(function Link(props, ref) {
  const { href, children, prefetch, replace, scroll, ...rest } = props;
  void prefetch;
  void replace;
  void scroll;
  const url = typeof href === 'string' ? href : href?.pathname ?? '#';
  return (
    <a ref={ref} href={url} {...rest}>
      {children}
    </a>
  );
});

export default Link;
