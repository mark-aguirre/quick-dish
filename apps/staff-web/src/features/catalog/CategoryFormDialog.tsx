"use client";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { type FormEvent, useState } from "react";
import type { KitchenStation, StationDestination } from "../kitchen/kitchen-schema";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { categorySchema } from "../shared/admin-schemas";
import {
  CATEGORY_NAME_MAX,
  duplicateNameNote,
  validateCategoryName,
  validatePosition,
} from "./category-view";

type Category = components["schemas"]["Category"];

/**
 * Where each station's orders go, said in the option itself: assigning Beverages to Bar should show that Bar
 * works its own board without the administrator leaving this dialog.
 */
const DESTINATION_LABELS: Readonly<Record<StationDestination, string>> = {
  KITCHEN_BOARD: "kitchen board",
  SEPARATE_BOARD: "its own board",
  NO_TICKET: "no ticket",
};

interface CategoryFormDialogProps {
  /** The category being edited, or nothing when adding one. */
  category?: Category;
  /** Every category, to warn about a name that is already taken. */
  categories: readonly Category[];
  /** The position offered to a new category. */
  suggestedPosition: number;
  /** The restaurant's kitchen stations; an empty list hides the picker, which is every restaurant's default. */
  stations: readonly KitchenStation[];
  /** True when the station list could not be read, so the form keeps the category's station untouched. */
  stationsUnavailable?: boolean;
  onSaved: (category: Category, created: boolean) => void;
  onClose: () => void;
}

/**
 * Adds a category or edits one. Editing only ever rewrites the category: the products assigned to it
 * are untouched, because the catalog API keeps the assignment on the product.
 */
export function CategoryFormDialog({
  category,
  categories,
  suggestedPosition,
  stations,
  stationsUnavailable = false,
  onSaved,
  onClose,
}: CategoryFormDialogProps) {
  const [name, setName] = useState(category?.name ?? "");
  const [position, setPosition] = useState(String(category?.position ?? suggestedPosition));
  const [available, setAvailable] = useState(category?.available ?? true);
  const [stationId, setStationId] = useState(category?.stationId ?? "");
  const [nameError, setNameError] = useState("");
  const [positionError, setPositionError] = useState("");
  const [failure, setFailure] = useState("");
  const [busy, setBusy] = useState(false);
  const titleId = "qc-form-title";
  const duplicate = duplicateNameNote(name, categories, category?.id);

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (busy) return;
    const nameProblem = validateCategoryName(name);
    const positionProblem = validatePosition(position);
    setNameError(nameProblem ?? "");
    setPositionError(positionProblem ?? "");
    setFailure("");
    if (nameProblem || positionProblem) return;

    setBusy(true);
    try {
      const saved = await adminRequest(
        category ? `/api/catalog/categories/${category.id}` : "/api/catalog/categories",
        categorySchema,
        {
          method: category ? "PUT" : "POST",
          body: JSON.stringify({
            name: name.trim(),
            position: Number(position),
            available,
            stationId: stationId === "" ? null : stationId,
          }),
        },
      );
      onSaved(saved, !category);
    } catch (problem) {
      setFailure(
        problem instanceof AdminApiError && problem.status === 400
          ? "Those details were rejected. Check the name and the display order."
          : "We couldn't save the category. Your details are still here, so try again.",
      );
    } finally {
      setBusy(false);
    }
  }

  return (
    <AccessibleDialog className="qc-dialog" labelledBy={titleId} onClose={onClose}>
      <form className="qc-dialog__form" noValidate onSubmit={submit}>
        <div className="qc-dialog__heading">
          <div>
            <h2 id={titleId}>{category ? `Edit ${category.name}` : "Add category"}</h2>
            <p>
              {category
                ? "Renaming or moving a category keeps every product in it."
                : "Group a few dishes together so guests find them faster."}
            </p>
          </div>
          <button className="qc-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}>
            <X aria-hidden="true" />
          </button>
        </div>

        <label className="qc-field">
          Category name
          <input
            data-dialog-initial-focus
            value={name}
            maxLength={CATEGORY_NAME_MAX}
            autoComplete="off"
            aria-invalid={nameError ? true : undefined}
            aria-describedby={`qc-name-hint${nameError ? " qc-name-error" : ""}`}
            onChange={(event) => {
              setName(event.target.value);
              setNameError("");
            }}
          />
          <span className="qc-field__hint" id="qc-name-hint">
            Guests see this on the menu. Up to {CATEGORY_NAME_MAX} characters.
          </span>
          {nameError && <span className="qc-field__error" id="qc-name-error">{nameError}</span>}
        </label>

        {duplicate && !nameError && (
          <p className="qc-notice qc-notice--warning" role="status">{duplicate}</p>
        )}

        <label className="qc-field qc-field--narrow">
          Display order
          <input
            type="number"
            inputMode="numeric"
            step="1"
            min="0"
            max="10000"
            value={position}
            aria-invalid={positionError ? true : undefined}
            aria-describedby={`qc-position-hint${positionError ? " qc-position-error" : ""}`}
            onChange={(event) => {
              setPosition(event.target.value);
              setPositionError("");
            }}
          />
          <span className="qc-field__hint" id="qc-position-hint">Lower numbers come first in the menu.</span>
          {positionError && <span className="qc-field__error" id="qc-position-error">{positionError}</span>}
        </label>

        {stations.length > 0 && (
          <label className="qc-field qc-field--narrow">
            Station
            <select
              value={stationId}
              disabled={stationsUnavailable}
              aria-describedby="qc-station-hint"
              onChange={(event) => setStationId(event.target.value)}
            >
              <option value="">Kitchen (default)</option>
              {stations.map((station) => (
                <option key={station.id} value={station.id}>
                  {`${station.name} — ${DESTINATION_LABELS[station.destination]}`}
                </option>
              ))}
            </select>
            <span className="qc-field__hint" id="qc-station-hint">
              The station decides where this category&apos;s dishes are made and which board they appear on. A
              product can be sent somewhere else on the Menu page.
            </span>
          </label>
        )}

        {stationsUnavailable && (
          <p className="qc-notice qc-notice--warning" role="status">
            Stations are unavailable. This category keeps its current station.
          </p>
        )}

        <label className="qc-check">
          <input type="checkbox" checked={available} onChange={(event) => setAvailable(event.target.checked)} />
          Visible to guests
        </label>

        <p className="qc-dialog__note">
          Illustrations come from the products inside a category, so a category has no picture to upload.
        </p>

        {failure && <p className="qc-notice qc-notice--alert" role="alert">{failure}</p>}

        <div className="qc-dialog__actions">
          <button className="qc-button qc-button--mint qd-focusable" type="button" onClick={onClose}>Cancel</button>
          <button className="qc-button qc-button--primary qd-focusable" type="submit" disabled={busy} aria-busy={busy || undefined}>
            {busy ? "Saving…" : category ? "Save category" : "Add category"}
          </button>
        </div>
      </form>
    </AccessibleDialog>
  );
}
