import { Fragment } from "react";

/**
 * A step's text with its `**bold**` runs turned into real emphasis. Article bodies name controls the way the
 * console labels them, and a cook scanning a step needs the control to stand out; this is the only Markdown
 * the body uses, so it is handled here rather than by parsing HTML we would then have to trust.
 */
export function HelpText({ children }: Readonly<{ children: string }>) {
  const parts = children.split("**");
  return (
    <>
      {parts.map((part, index) => (
        <Fragment key={index}>{index % 2 === 1 ? <strong>{part}</strong> : part}</Fragment>
      ))}
    </>
  );
}
