import type { ReactNode, SVGProps } from "react";

type IconProps = Omit<SVGProps<SVGSVGElement>, "children">;

function Icon({ children, ...props }: IconProps & { children: ReactNode }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2.4} strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false" {...props}>
      {children}
    </svg>
  );
}

export const PlusIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="M12 5v14M5 12h14" />
  </Icon>
);

export const MinusIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="M5 12h14" />
  </Icon>
);

export const SearchIcon = (props: IconProps) => (
  <Icon {...props}>
    <circle cx="11" cy="11" r="7" />
    <path d="m20 20-4-4" />
  </Icon>
);

export const TableIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="M4 10h16M6 10v9M18 10v9M8 6h8a2 2 0 0 1 2 2v2H6V8a2 2 0 0 1 2-2Z" />
  </Icon>
);

export const CartIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="M3 4h2l2 11h10l3-8H6M9 20h.01M17 20h.01" />
  </Icon>
);

export const ChevronRightIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="m9 18 6-6-6-6" />
  </Icon>
);

export const BackArrowIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="m15 18-6-6 6-6M9 12h11" />
  </Icon>
);

export const ForwardArrowIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="m14 6 6 6-6 6M4 12h16" />
  </Icon>
);

export const TagIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="M20 13 13 20l-9-9V4h7l9 9Z" />
    <circle cx="8.5" cy="8.5" r="1" />
  </Icon>
);

export const IdentificationIcon = (props: IconProps) => (
  <Icon {...props}>
    <rect x="3" y="5" width="18" height="14" rx="2" />
    <circle cx="8" cy="10" r="2" />
    <path d="M5.5 16c.7-1.8 1.5-2.7 2.5-2.7s1.8.9 2.5 2.7M13 9h5M13 13h5" />
  </Icon>
);

export const InformationIcon = (props: IconProps) => (
  <Icon {...props}>
    <circle cx="12" cy="12" r="9" />
    <path d="M12 11v6M12 7h.01" />
  </Icon>
);

export const CheckIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="m5 12 4 4L19 6" />
  </Icon>
);

export const LockIcon = (props: IconProps) => (
  <Icon {...props}>
    <rect x="5" y="10" width="14" height="10" rx="2" />
    <path d="M8 10V7a4 4 0 0 1 8 0v3M12 14v2" />
  </Icon>
);

export const CloseIcon = (props: IconProps) => (
  <Icon {...props}>
    <path d="M6 6l12 12M18 6 6 18" />
  </Icon>
);

export const DishIcon = (props: IconProps) => (
  <Icon strokeWidth={1.8} {...props}>
    <path d="M7 3v7a2 2 0 0 0 2 2v9M11 3v7M7 3v7M17 3c-2 1.5-3 4-3 7h3v11" />
  </Icon>
);
