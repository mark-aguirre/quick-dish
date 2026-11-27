"use client";

import type { components } from "@quickdish/api-client";
import { FormEvent, useCallback, useEffect, useState } from "react";
import { StaffStatusBadge } from "../../components/StaffStatusBadge";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { adminRequest, adminVoid } from "../shared/admin-api";
import { categoryPageSchema, categorySchema } from "../shared/admin-schemas";

type Category = components["schemas"]["Category"];

export function CategoryManager() {
  const [items, setItems] = useState<Category[]>([]);
  const [state, setState] = useState<"loading" | "ready" | "error">("loading");
  const [editing, setEditing] = useState<Category>();
  const [deleting, setDeleting] = useState<Category>();
  const [menuId, setMenuId] = useState<string>();
  const [busyId, setBusyId] = useState<string>();
  const [name, setName] = useState("");
  const [position, setPosition] = useState("0");
  const [available, setAvailable] = useState(true);
  const [message, setMessage] = useState("");

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const page = await adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal });
      setItems(page.items);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [load]);

  function reset() {
    setEditing(undefined);
    setName("");
    setPosition("0");
    setAvailable(true);
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    setMessage("");
    const value = { name: name.trim(), position: Number(position), available };
    if (!value.name || !Number.isInteger(value.position)) {
      setMessage("Enter a category name and whole-number position.");
      return;
    }
    try {
      const saved = await adminRequest(
        editing ? `/api/catalog/categories/${editing.id}` : "/api/catalog/categories",
        categorySchema,
        { method: editing ? "PUT" : "POST", body: JSON.stringify(value) },
      );
      setItems((current) => editing
        ? current.map((item) => item.id === saved.id ? saved : item)
        : [...current, saved]);
      setMessage(editing ? "Category saved." : "Category added.");
      reset();
    } catch {
      setMessage("We couldn't save the category. Try again.");
    }
  }

  function startEdit(item: Category) {
    setEditing(item);
    setName(item.name);
    setPosition(String(item.position));
    setAvailable(item.available);
  }

  async function toggleAvailability(item: Category) {
    setMessage("");
    setBusyId(item.id);
    try {
      const saved = await adminRequest(`/api/catalog/categories/${item.id}`, categorySchema, {
        method: "PUT",
        body: JSON.stringify({ name: item.name, position: item.position, available: !item.available }),
      });
      setItems((current) => current.map((entry) => entry.id === saved.id ? saved : entry));
      setMessage(`${saved.name} is now ${saved.available ? "available" : "hidden"}.`);
    } catch {
      setMessage("We couldn't change category availability. Try again.");
    } finally {
      setBusyId(undefined);
    }
  }

  async function remove(item: Category) {
    setMessage("");
    setBusyId(item.id);
    try {
      await adminVoid(`/api/catalog/categories/${item.id}`, { method: "DELETE" });
      setItems((current) => current.filter(({ id }) => id !== item.id));
      setMessage("Category deleted.");
      setDeleting(undefined);
    } catch {
      setMessage("We couldn't delete the category. Try again.");
    } finally {
      setBusyId(undefined);
    }
  }

  return (
    <section className="qa-section" aria-labelledby="categories-heading">
      <div className="qa-section__heading">
        <div>
          <h2 id="categories-heading">Category setup</h2>
          <p>Organize the menu and control which sections customers can see.</p>
        </div>
      </div>

      <form className="qa-form qa-form--inline qa-create-panel" onSubmit={submit}>
        <label>Category name<input value={name} onChange={(event) => setName(event.target.value)} /></label>
        <label>Category position<input type="number" step="1" value={position} onChange={(event) => setPosition(event.target.value)} /></label>
        <label className="qa-check"><input type="checkbox" checked={available} onChange={(event) => setAvailable(event.target.checked)} /> Available</label>
        <button className="qa-primary" type="submit">{editing ? "Save category" : "Add category"}</button>
        {editing && <button type="button" onClick={reset}>Cancel</button>}
      </form>

      {message && <p className="qa-feedback" role={message.includes("couldn't") ? "alert" : "status"}>{message}</p>}
      {state === "loading" && <p role="status">Loading categories…</p>}
      {state === "error" && (
        <div className="qa-state" role="alert">
          <p>We couldn&apos;t load categories.</p>
          <button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button>
        </div>
      )}
      {state === "ready" && items.length === 0 && <p className="qa-state">No categories yet.</p>}
      {state === "ready" && items.length > 0 && (
        <ul className="qa-list qa-list--cards">
          {items.map((item) => (
            <li key={item.id}>
              <div>
                <strong>{item.name}</strong>
                <span>Position {item.position}</span>
                <StaffStatusBadge status={item.available ? "AVAILABLE" : "HIDDEN"} label="Category visibility" />
              </div>
              <div className="qa-actions">
                <button
                  type="button"
                  disabled={busyId === item.id}
                  aria-label={`${item.available ? "Hide" : "Show"} ${item.name}`}
                  onClick={() => void toggleAvailability(item)}
                >
                  {item.available ? "Hide" : "Show"}
                </button>
                <button type="button" aria-label={`Edit ${item.name}`} onClick={() => startEdit(item)}>Edit</button>
                <div className="qa-overflow">
                  <button
                    type="button"
                    aria-label={`More actions for ${item.name}`}
                    aria-expanded={menuId === item.id}
                    onClick={() => setMenuId((current) => current === item.id ? undefined : item.id)}
                  >
                    More
                  </button>
                  {menuId === item.id && (
                    <div className="qa-overflow__panel">
                      <button
                        className="qa-danger"
                        type="button"
                        aria-label={`Delete ${item.name}`}
                        onClick={() => { setMenuId(undefined); setDeleting(item); }}
                      >
                        Delete
                      </button>
                    </div>
                  )}
                </div>
              </div>
            </li>
          ))}
        </ul>
      )}

      {deleting && (
        <AccessibleDialog labelledBy="delete-category-title" onClose={() => setDeleting(undefined)}>
          <h2 id="delete-category-title">Delete {deleting.name}?</h2>
          <p>Products in this category may need to be moved, and customers will no longer see it.</p>
          <div className="qa-actions">
            <button className="qa-danger" type="button" disabled={busyId === deleting.id} onClick={() => void remove(deleting)}>
              {busyId === deleting.id ? "Deleting…" : "Delete category"}
            </button>
            <button type="button" data-dialog-initial-focus onClick={() => setDeleting(undefined)}>Keep category</button>
          </div>
        </AccessibleDialog>
      )}
    </section>
  );
}
