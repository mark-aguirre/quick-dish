"use client";

/** Width of the exported PNG. 1024px prints cleanly at the 2 in table-card size used on the sheet. */
const PNG_WIDTH = 1024;

/**
 * Rasterises the QR code the API produced. The source is the same SVG shown on screen, drawn on a white
 * background so the modules stay black on white and the quiet zone survives the export.
 */
export async function svgUrlToPngBlob(svgUrl: string, width = PNG_WIDTH): Promise<Blob> {
  const image = new Image();
  await new Promise<void>((resolve, reject) => {
    image.onload = () => resolve();
    image.onerror = () => reject(new Error("The QR code image could not be read."));
    image.src = svgUrl;
  });
  const ratio = image.naturalWidth > 0 ? image.naturalHeight / image.naturalWidth : 1;
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = Math.max(1, Math.round(width * ratio));
  const context = canvas.getContext("2d");
  if (!context) throw new Error("This browser cannot export the QR code as a PNG.");
  context.fillStyle = "#ffffff";
  context.fillRect(0, 0, canvas.width, canvas.height);
  context.drawImage(image, 0, 0, canvas.width, canvas.height);
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/png"));
  if (!blob) throw new Error("This browser cannot export the QR code as a PNG.");
  return blob;
}

/** Saves a blob under a name staff can recognise later, e.g. `quickdish-table-02-qr.png`. */
export function downloadBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.hidden = true;
  document.body.append(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 0);
}
