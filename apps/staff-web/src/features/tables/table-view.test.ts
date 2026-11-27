import { describe, expect, it } from "vitest";
import {
  filterTables,
  filtersFor,
  occupiedLabelsOf,
  qrFileBase,
  selectionAnnouncement,
  summarizeTables,
  toTableViews,
} from "./table-view";

function apiTable(label: string, active = true) {
  return {
    id: `id-${label}`,
    label,
    active,
    tokenIssuedAt: "2026-11-23T01:00:00Z",
    tokenExpiresAt: null,
    createdAt: "2026-11-23T01:00:00Z",
    chairCount: 4,
    enabledChairCount: 4,
    chairs: [],
  };
}

/** The floor the design was drawn for: six tables, three free, two in use, one booked. */
const floor = [
  apiTable("Table 01"),
  apiTable("Table 02"),
  apiTable("Table 03"),
  apiTable("Table 04"),
  apiTable("Table 05"),
  apiTable("Table 06"),
];
const facts = {
  occupied: new Set(["table 02", "table 05"]),
  reserved: new Set(["table 04"]),
  seats: new Map([
    ["table 01", 2],
    ["table 02", 4],
    ["table 03", 4],
    ["table 04", 2],
    ["table 05", 4],
    ["table 06", 4],
  ]),
};

describe("table views", () => {
  it("derives each status from the floor rather than a manual switch", () => {
    const views = toTableViews(floor, facts);

    expect(views.map((view) => [view.label, view.status, view.seats])).toEqual([
      ["Table 01", "available", 2],
      ["Table 02", "occupied", 4],
      ["Table 03", "available", 4],
      ["Table 04", "reserved", 2],
      ["Table 05", "occupied", 4],
      ["Table 06", "available", 4],
    ]);
    expect(summarizeTables(views)).toEqual({ total: 6, available: 3, occupied: 2, reserved: 1, offline: 0 });
  });

  it("treats a deactivated table as out of service, whatever else is true of it", () => {
    const views = toTableViews([apiTable("Table 07", false)], { occupied: new Set(["table 07"]) });

    expect(views[0].status).toBe("offline");
    expect(filtersFor(views)).toEqual(["all", "available", "occupied", "reserved", "offline"]);
  });

  it("offers the four core filters while every table can take orders", () => {
    expect(filtersFor(toTableViews(floor, facts))).toEqual(["all", "available", "occupied", "reserved"]);
  });

  it("reads occupancy from open kitchen orders only", () => {
    const occupied = occupiedLabelsOf([
      { tableNumber: "Table 02", status: "PREPARING" },
      { tableNumber: " table 05 ", status: "READY" },
      { tableNumber: "Table 06", status: "COMPLETED" },
    ]);

    expect([...occupied].sort()).toEqual(["table 02", "table 05"]);
  });

  it("sorts tables the way staff read them, not as text", () => {
    const views = toTableViews([apiTable("Table 10"), apiTable("Table 2")], {});

    expect(views.map((view) => view.label)).toEqual(["Table 2", "Table 10"]);
  });

  it("combines the search term with the status filter", () => {
    const views = toTableViews(floor, facts);

    expect(filterTables(views, "0", "occupied").map((view) => view.label)).toEqual(["Table 02", "Table 05"]);
    expect(filterTables(views, "02", "occupied").map((view) => view.label)).toEqual(["Table 02"]);
    expect(filterTables(views, "02", "available")).toEqual([]);
    expect(filterTables(views, "  ", "all")).toHaveLength(6);
  });

  it("names a downloaded QR after its table", () => {
    expect(qrFileBase("Table 02")).toBe("quickdish-table-02-qr");
    expect(qrFileBase("Patio / One")).toBe("quickdish-patio-one-qr");
    expect(qrFileBase("—")).toBe("quickdish-table-qr");
  });

  it("announces a selected table by name, seats and state", () => {
    const views = toTableViews(floor, facts);

    expect(selectionAnnouncement(views[1])).toBe("Table 02 selected. 4 seats Occupied Its QR code is shown.");
  });
});
