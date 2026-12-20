interface StaffNavIconProps {
  id: string;
}

const iconProps = {
  fill: "none",
  stroke: "currentColor",
  strokeLinecap: "round" as const,
  strokeLinejoin: "round" as const,
  strokeWidth: 1.8,
};

export function QuickDishMark() {
  return (
    <svg viewBox="0 0 40 40" aria-hidden="true" focusable="false">
      <path d="M11 18.5h18v4.2c0 5.4-3.8 9.3-9 9.3s-9-3.9-9-9.3v-4.2Z" {...iconProps} />
      <path d="M8.5 18.5h23M15 14.5c.2-2.4 2.1-4.2 5-4.2s4.8 1.8 5 4.2M20 10.3V7" {...iconProps} />
      <path d="M8.8 24H6.5a2.5 2.5 0 0 1 0-5H9m22 5h2.5a2.5 2.5 0 0 0 0-5H31" {...iconProps} />
      <circle cx="16.5" cy="22.5" r="1" fill="currentColor" />
      <circle cx="23.5" cy="22.5" r="1" fill="currentColor" />
      <path d="M17 27c1.8 1.3 4.2 1.3 6 0" {...iconProps} />
    </svg>
  );
}

export function StaffNavIcon({ id }: StaffNavIconProps) {
  let icon: React.ReactNode;

  switch (id) {
    case "home":
      icon = (
        <>
          <path d="M4 10.5 12 4l8 6.5V20H4v-9.5Z" />
          <path d="M9.5 20v-5.5h5V20" />
        </>
      );
      break;
    case "menu":
      icon = (
        <>
          <path d="M4 5h16M5.5 9h13l-1 10h-11l-1-10Z" />
          <path d="M9 9a3 3 0 0 1 6 0M12 3v2" />
        </>
      );
      break;
    case "categories":
      icon = (
        <>
          <rect x="4" y="4" width="6" height="6" rx="1" />
          <rect x="14" y="4" width="6" height="6" rx="1" />
          <rect x="4" y="14" width="6" height="6" rx="1" />
          <rect x="14" y="14" width="6" height="6" rx="1" />
        </>
      );
      break;
    case "tables":
      icon = (
        <>
          <path d="M4 8h16M6 8v10m12-10v10M3 12h18" />
          <path d="M9 12v6m6-6v6" />
        </>
      );
      break;
    case "order-entry":
      icon = (
        <>
          <path d="M7 4h10v16H7zM9 4V2h6v2" />
          <path d="M12 9v6m-3-3h6" />
        </>
      );
      break;
    case "orders":
      icon = (
        <>
          <path d="M7 4h10v16H7zM9 4V2h6v2" />
          <path d="M10 9h4m-4 4h4m-4 4h3" />
        </>
      );
      break;
    case "shift":
      icon = (
        <>
          <rect x="3" y="8" width="18" height="11" rx="2" />
          <path d="M3 12h18M10 15.5h4" />
          <path d="M8 8V6a4 4 0 0 1 8 0v2" />
        </>
      );
      break;
    case "discounts":
      icon = (
        <>
          <path d="M4 7h16v10H4z" />
          <path d="M8 12h8M12 9v6" />
          <circle cx="7" cy="10" r="1" /><circle cx="17" cy="14" r="1" />
        </>
      );
      break;
    case "promotions":
      icon = (
        <>
          <path d="M4 9h16v11H4zM3 9h18V5H3zM12 5v15M8.5 5C6 5 5 2 7.5 2 10 2 12 5 12 5m3.5 0C18 5 19 2 16.5 2 14 2 12 5 12 5" />
        </>
      );
      break;
    case "payments":
      icon = (
        <>
          <rect x="3" y="5" width="18" height="14" rx="2" />
          <path d="M3 9h18M7 15h4" />
        </>
      );
      break;
    case "reports":
      icon = (
        <>
          <path d="M4 20V4m0 16h16" />
          <path d="M8 16v-4m4 4V8m4 8v-6" />
        </>
      );
      break;
    case "kitchen":
      icon = (
        <>
          <path d="M6 10a6 6 0 0 1 12 0v1H6v-1Z" />
          <path d="M4 11h16v3a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4v-3Zm5 7v3m6-3v3" />
        </>
      );
      break;
    case "audit":
      icon = (
        <>
          <path d="M12 3l7 3v5c0 4.3-2.9 7.6-7 9-4.1-1.4-7-4.7-7-9V6l7-3Z" />
          <path d="m9 12 2 2 4-4" />
        </>
      );
      break;
    case "privacy":
      icon = (
        <>
          <rect x="5" y="11" width="14" height="9" rx="2" />
          <path d="M8.5 11V8a3.5 3.5 0 0 1 7 0v3" />
        </>
      );
      break;
    case "staff":
      icon = (
        <>
          <circle cx="9" cy="8" r="3.2" />
          <path d="M3.5 20c0-3.2 2.5-5.3 5.5-5.3s5.5 2.1 5.5 5.3" />
          <path d="M16 5.2a3 3 0 0 1 0 5.8M17.5 14.9c1.9.6 3 2.4 3 5.1" />
        </>
      );
      break;
    case "settings":
      icon = (
        <>
          <circle cx="12" cy="12" r="3" />
          <path d="M12 3.5v2m0 13v2M5.5 7.5l1.7 1M16.8 15.5l1.7 1M5.5 16.5l1.7-1M16.8 8.5l1.7-1" />
        </>
      );
      break;
    default:
      icon = <circle cx="12" cy="12" r="7" />;
  }

  return (
    <span className="qs-nav__icon" aria-hidden="true">
      <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false" {...iconProps}>
        {icon}
      </svg>
    </span>
  );
}
