/** One of the line icons in `public/icons`, drawn as a decorative image so the text beside it names the control. */
export function TileIcon({ name, size = 48 }: Readonly<{ name: string; size?: number }>) {
  // The icons are static local SVGs with a fixed stroke; a plain image keeps them working in the standalone container.
  // eslint-disable-next-line @next/next/no-img-element
  return <img src={`/icons/${name}.svg`} width={size} height={size} alt="" aria-hidden="true" className="qh-icon" />;
}
