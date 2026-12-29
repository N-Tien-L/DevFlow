import clsx from 'clsx';
import type { SVGProps } from 'react';

function Icon({ className, children, ...props }: SVGProps<SVGSVGElement>) {
  return (
    <svg
      className={clsx('size-4', className)}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={2}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      {...props}
    >
      {children}
    </svg>
  );
}

export function DashboardIcon(props: SVGProps<SVGSVGElement>) {
  return (
    <Icon {...props}>
      <rect x="3" y="3" width="7" height="9" rx="1" />
      <rect x="14" y="3" width="7" height="5" rx="1" />
      <rect x="14" y="12" width="7" height="9" rx="1" />
      <rect x="3" y="16" width="7" height="5" rx="1" />
    </Icon>
  );
}

export function ChecklistIcon(props: SVGProps<SVGSVGElement>) {
  return <Icon {...props}><path d="m3 17 2 2 4-4M3 7l2 2 4-4M13 6h8M13 12h8M13 18h8" /></Icon>;
}

export function ActivityIcon(props: SVGProps<SVGSVGElement>) {
  return <Icon {...props}><path d="M22 12h-4l-3 8L9 4l-3 8H2" /></Icon>;
}

export function ArrowUpRightIcon(props: SVGProps<SVGSVGElement>) {
  return <Icon {...props}><path d="M7 7h10v10M7 17 17 7" /></Icon>;
}

export function CircleXIcon(props: SVGProps<SVGSVGElement>) {
  return <Icon {...props}><circle cx="12" cy="12" r="10" /><path d="m15 9-6 6M9 9l6 6" /></Icon>;
}
