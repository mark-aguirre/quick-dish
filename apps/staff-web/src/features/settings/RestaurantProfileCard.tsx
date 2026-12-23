"use client";

import { useState } from "react";
import { staffProductImageUrl } from "../catalog/product-image-url";
import { adminRequest } from "../shared/admin-api";
import { productImageSchema } from "../shared/admin-schemas";
import { MAX_NAME_LENGTH, nameError } from "./settings-view";

interface RestaurantProfileCardProps {
  name: string;
  slug: string;
  logoImageId: string | null;
  busy: boolean;
  onNameChange(name: string): void;
  onLogoChange(logoImageId: string | null): void;
}

/**
 * The display name and the logo. A chosen file is uploaded straight away through the existing product-image
 * operation, which validates the bytes and counts against the same quota as a dish photo; only the returned
 * image id is held here, so nothing reaches the restaurant until the administrator saves.
 */
export function RestaurantProfileCard({ name, slug, logoImageId, busy, onNameChange, onLogoChange }: RestaurantProfileCardProps) {
  const [uploading, setUploading] = useState(false);
  const [uploadError, setUploadError] = useState<string>();
  const error = nameError(name);
  const logoUrl = staffProductImageUrl(logoImageId);

  async function upload(file: File | undefined) {
    if (!file) return;
    setUploadError(undefined);
    setUploading(true);
    try {
      const form = new FormData();
      form.set("file", file);
      const image = await adminRequest("/api/catalog/product-images", productImageSchema, { method: "POST", body: form });
      onLogoChange(image.id);
    } catch {
      setUploadError("We couldn't upload that image. Use a JPEG, PNG or WebP file under 5 MB.");
    } finally {
      setUploading(false);
    }
  }

  return (
    <section className="qst-card" aria-labelledby="qst-profile-title">
      <div className="qst-card__head">
        <h2 id="qst-profile-title">Restaurant profile</h2>
        <p>Diners see this name and logo on every menu and order.</p>
      </div>
      <div className="qst-profile">
        <div className="qst-field">
          <label htmlFor="qst-name">Restaurant name</label>
          <input id="qst-name" value={name} maxLength={MAX_NAME_LENGTH} disabled={busy} autoComplete="organization" aria-invalid={error ? true : undefined} aria-describedby={error ? "qst-name-error" : "qst-slug"} onChange={(event) => onNameChange(event.target.value)} />
          <p className="qst-hint" id="qst-slug">Your ordering code stays {slug}, so printed QR codes keep working.</p>
          {error && <p className="qst-error" id="qst-name-error" role="alert">{error}</p>}
        </div>
        <div className="qst-logo">
          {logoUrl ? (
            // eslint-disable-next-line @next/next/no-img-element
            <img className="qst-logo__image" src={logoUrl} alt={`${name} logo`} width={72} height={72} />
          ) : (
            <span className="qst-logo__empty" aria-hidden="true">{(name.trim()[0] ?? "Q").toLocaleUpperCase()}</span>
          )}
          <div className="qst-logo__actions">
            <label className="qst-logo__pick">
              <span>{logoImageId ? "Replace logo" : "Add logo"}</span>
              <input type="file" accept="image/jpeg,image/png,image/webp" disabled={busy || uploading} onChange={(event) => void upload(event.target.files?.[0])} />
            </label>
            {logoImageId && (
              <button className="qst-button" type="button" disabled={busy || uploading} onClick={() => { setUploadError(undefined); onLogoChange(null); }}>Remove logo</button>
            )}
            <p className="qst-hint">JPEG, PNG or WebP, up to 5 MB.</p>
            {uploading && <p className="qst-hint" role="status">Uploading…</p>}
            {uploadError && <p className="qst-error" role="alert">{uploadError}</p>}
          </div>
        </div>
      </div>
    </section>
  );
}
