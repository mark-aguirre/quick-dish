import { act, fireEvent, render, screen, within } from "@testing-library/react";
import { StrictMode } from "react";
import { renderToString } from "react-dom/server";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CartProvider } from "../cart/CartProvider";
import { cartStorageKey } from "../cart/cart-storage";
import { INASAL_ID, RICE_ID, SCENE, SISIG_ID, menu } from "./menu.fixture";
import { MenuScreen } from "./MenuScreen";
import type { PublicMenu } from "./menu-model";

function screenFor(data: PublicMenu = menu, etag = '"7-aaaaaaaa"') {
  return (
    <CartProvider scene={SCENE} menuVersion={data.menuVersion}>
      <MenuScreen scene={SCENE} menu={data} etag={etag} />
    </CartProvider>
  );
}

function renderMenu(data: PublicMenu = menu) {
  return render(screenFor(data));
}

function highlightedMenu(): PublicMenu {
  return {
    ...menu,
    categories: menu.categories.map((category) => ({
      ...category,
      products: category.products.map((product) => ({
        ...product,
        mostOrderedRank: product.id === RICE_ID ? 1 : product.id === SISIG_ID ? 2 : null,
        chefRecommended: product.id === SISIG_ID || product.id === INASAL_ID,
      })),
    })),
  };
}

function dock() {
  return screen.getByRole("region", { name: "Your order" });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("MenuScreen identity and categories", () => {
  it("shows the restaurant, table, chair, and the first category", () => {
    renderMenu();
    expect(screen.getByRole("heading", { level: 1, name: "Mang Tomas Grill" })).toBeInTheDocument();
    expect(screen.getAllByText("Table 12 · Chair 03").length).toBeGreaterThan(0);
    expect(screen.getByText("You’re ordering from Table 12 · Chair 03")).toBeInTheDocument();
    expect(screen.getByText("QuickDish")).toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "Best sellers" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Pork sisig" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Most ordered/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Chef recommends/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Iced tea" })).not.toBeInTheDocument();
  });

  it("puts merchant highlights first in the category side panel and reuses the normal dish list", () => {
    renderMenu(highlightedMenu());

    const rail = screen.getByRole("navigation", { name: "Menu categories" });
    const mostOrdered = within(rail).getByRole("button", { name: /Most ordered/ });
    const recommended = within(rail).getByRole("button", { name: /Chef recommends/ });
    expect(within(rail).getAllByRole("button").slice(0, 2)).toEqual([mostOrdered, recommended]);
    expect(mostOrdered).toHaveAttribute("aria-current", "true");
    expect(screen.getByRole("heading", { level: 2, name: "Most ordered" })).toBeInTheDocument();
    expect(screen.getAllByRole("listitem").filter((item) => item.closest(".cm-menu__list"))[0]).toHaveTextContent("Garlic fried rice");
    fireEvent.click(screen.getByRole("button", { name: "Add Garlic fried rice" }));
    expect(dock()).toHaveTextContent("₱55.00");

    fireEvent.click(recommended);
    expect(recommended).toHaveAttribute("aria-current", "true");
    expect(screen.getByRole("heading", { level: 2, name: "Chef recommends" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Choose options for Pork sisig" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Chicken inasal" })).toBeInTheDocument();
  });

  it("keeps highlight choices in the side panel while search temporarily clears the selection", () => {
    renderMenu(highlightedMenu());
    const rail = screen.getByRole("navigation", { name: "Menu categories" });
    fireEvent.change(screen.getByRole("searchbox", { name: "Search the menu" }), { target: { value: "tea" } });
    expect(within(rail).getByRole("button", { name: /Most ordered/ })).not.toHaveAttribute("aria-current");
    expect(within(rail).getByRole("button", { name: /Chef recommends/ })).not.toHaveAttribute("aria-current");
    expect(screen.getByRole("button", { name: "Iced tea" })).toBeInTheDocument();
  });

  it("switches category with a native button, so keyboard and touch both work", () => {
    renderMenu();
    const rail = screen.getByRole("navigation", { name: "Menu categories" });
    const drinks = within(rail).getByRole("button", { name: /Drinks/ });
    expect(drinks.tagName).toBe("BUTTON");
    expect(within(rail).getByRole("button", { name: /Best sellers/ })).toHaveAttribute("aria-current", "true");
    fireEvent.click(drinks);
    expect(drinks).toHaveAttribute("aria-current", "true");
    expect(screen.getByRole("heading", { level: 2, name: "Drinks" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Iced tea" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Pork sisig" })).not.toBeInTheDocument();
  });

  it("counts the items of each category", () => {
    renderMenu();
    const rail = screen.getByRole("navigation", { name: "Menu categories" });
    expect(within(rail).getByRole("button", { name: /Best sellers/ })).toHaveTextContent("3 items");
  });

  it("searches the whole menu and recovers from an empty result", () => {
    renderMenu();
    const search = screen.getByRole("searchbox", { name: "Search the menu" });
    fireEvent.change(search, { target: { value: "TEA" } });
    expect(screen.getByRole("heading", { level: 2, name: "Search results" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Iced tea" })).toBeInTheDocument();
    fireEvent.change(search, { target: { value: "zzz" } });
    expect(screen.getByText("No dishes match “zzz”.")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Clear search" }));
    expect(search).toHaveValue("");
    expect(screen.getByRole("heading", { level: 2, name: "Best sellers" })).toBeInTheDocument();
  });

  it("explains an empty menu", () => {
    renderMenu({ ...menu, categories: [] });
    expect(screen.getByText("This menu has no dishes yet.")).toBeInTheDocument();
  });

  it("keeps an unusually long name inside the header and rows", () => {
    const longName = "Mang Tomas Grill and Seafood Restaurant of the Greater Metro Manila Area";
    renderMenu({ ...menu, restaurant: { name: longName, slug: "long", logoUrl: null }, table: { label: "Garden terrace table number twenty-four" } });
    expect(screen.getByRole("heading", { level: 1 })).toHaveAttribute("title", longName);
    expect(screen.getByText("Garden terrace table number twenty-four · Chair 03")).toHaveClass("cm-table__label");
  });
});

describe("MenuScreen ordering", () => {
  it("adds a plain dish from the row and steps its quantity", () => {
    renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Add Garlic fried rice" }));
    expect(dock()).toHaveTextContent("₱55.00");
    fireEvent.click(screen.getByRole("button", { name: "Add one Garlic fried rice" }));
    expect(dock()).toHaveTextContent("₱110.00");
    expect(within(dock()).getByText("2 items")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Remove one Garlic fried rice" }));
    fireEvent.click(screen.getByRole("button", { name: "Remove Garlic fried rice from order" }));
    expect(dock()).toHaveTextContent("₱0.00");
    expect(screen.getByRole("button", { name: "Add Garlic fried rice" })).toBeInTheDocument();
  });

  it("blocks Add until every required modifier group is satisfied", () => {
    renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Choose options for Pork sisig" }));
    const sheet = screen.getByRole("dialog", { name: "Pork sisig" });
    const add = within(sheet).getByRole("button", { name: /^Add to order/ });
    expect(add).toBeDisabled();
    expect(within(sheet).getByText("Still needed: Size")).toBeInTheDocument();
    expect(within(sheet).getByText("Required · Choose 1")).toBeInTheDocument();
    fireEvent.click(within(sheet).getByRole("radio", { name: /Large/ }));
    expect(add).toBeEnabled();
    expect(add).toHaveTextContent("₱195.00");
    fireEvent.click(add);
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(dock()).toHaveTextContent("₱195.00");
    expect(within(dock()).getByText("1 item")).toBeInTheDocument();
  });

  it("limits a group to the number of options it really offers", () => {
    renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Choose options for Chicken inasal" }));
    const sheet = screen.getByRole("dialog", { name: "Chicken inasal" });
    expect(within(sheet).getByText("Optional · Choose up to 2")).toBeInTheDocument();
    fireEvent.click(within(sheet).getByRole("checkbox", { name: /Extra rice/ }));
    fireEvent.click(within(sheet).getByRole("checkbox", { name: /Atchara/ }));
    expect(within(sheet).getByRole("checkbox", { name: /Egg/ })).toBeDisabled();
    fireEvent.click(within(sheet).getByRole("checkbox", { name: /Atchara/ }));
    expect(within(sheet).getByRole("checkbox", { name: /Egg/ })).toBeEnabled();
  });

  it("never lets an unavailable dish be added", () => {
    renderMenu();
    fireEvent.click(within(screen.getByRole("navigation", { name: "Menu categories" })).getByRole("button", { name: /Drinks/ }));
    const unavailable = screen.getByRole("button", { name: "Mystery soup is unavailable" });
    expect(unavailable).toBeDisabled();
    expect(screen.getByText("Unavailable")).toBeInTheDocument();
    fireEvent.click(unavailable);
    fireEvent.click(screen.getByRole("button", { name: "Mystery soup" }));
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(dock()).toHaveTextContent("₱0.00");
  });

  it("keeps the same dish with different modifiers as separate lines that match the dock", () => {
    renderMenu();
    for (const size of [/Regular/, /Large/]) {
      fireEvent.click(screen.getByRole("button", { name: "Choose options for Pork sisig" }));
      const sheet = screen.getByRole("dialog", { name: "Pork sisig" });
      fireEvent.click(within(sheet).getByRole("radio", { name: size }));
      fireEvent.click(within(sheet).getByRole("button", { name: /^Add to order/ }));
    }
    expect(within(dock()).getByText("2 items")).toBeInTheDocument();
    expect(dock()).toHaveTextContent("₱360.00");
    fireEvent.click(within(dock()).getByRole("button", { name: /View order/ }));
    const cart = screen.getByRole("dialog", { name: "Your order" });
    const lines = within(cart).getAllByRole("listitem");
    expect(lines).toHaveLength(2);
    expect(lines[0]).toHaveTextContent("Regular");
    expect(lines[1]).toHaveTextContent("Large");
    expect(within(cart).getByText("Total")).toBeInTheDocument();
    expect(cart).toHaveTextContent("₱360.00");
    expect(within(cart).getByRole("link", { name: "Checkout" })).toHaveAttribute("href", `/t/${SCENE}/checkout`);
  });

  it("limits the note to 500 characters and shows it in the order", () => {
    renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Choose options for Chicken inasal" }));
    const sheet = screen.getByRole("dialog", { name: "Chicken inasal" });
    const note = within(sheet).getByRole("textbox", { name: /Note for the kitchen/ });
    expect(note).toHaveAttribute("maxlength", "500");
    fireEvent.change(note, { target: { value: "No sauce please" } });
    fireEvent.click(within(sheet).getByRole("button", { name: /^Add to order/ }));
    fireEvent.click(within(dock()).getByRole("button", { name: /View order/ }));
    expect(within(screen.getByRole("dialog", { name: "Your order" })).getByText("Note: No sauce please")).toBeInTheDocument();
  });

  it("changes quantity and removes lines from the order, and the dock follows", () => {
    renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Add Garlic fried rice" }));
    fireEvent.click(within(dock()).getByRole("button", { name: /View order/ }));
    const cart = screen.getByRole("dialog", { name: "Your order" });
    fireEvent.click(within(cart).getByRole("button", { name: "Add one Garlic fried rice" }));
    expect(cart).toHaveTextContent("₱110.00");
    fireEvent.click(within(cart).getByRole("button", { name: "Remove one Garlic fried rice" }));
    fireEvent.click(within(cart).getByRole("button", { name: "Remove Garlic fried rice from order" }));
    expect(within(cart).getByText("Your order is empty.")).toBeInTheDocument();
    fireEvent.click(within(cart).getByRole("button", { name: "Back to menu" }));
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(within(dock()).getByRole("button", { name: /View order/ })).toBeDisabled();
  });
});

describe("MenuScreen sheets", () => {
  it("stays open under React StrictMode, which mounts effects twice in development", () => {
    render(<StrictMode>{screenFor()}</StrictMode>);
    fireEvent.click(screen.getByRole("button", { name: "Choose options for Pork sisig" }));
    expect(screen.getByRole("dialog", { name: "Pork sisig" })).toHaveAttribute("open");
  });

  it("closes with Escape and gives focus back to the control that opened it", async () => {
    renderMenu();
    const opener = screen.getByRole("button", { name: "Choose options for Pork sisig" });
    opener.focus();
    fireEvent.click(opener);
    const dialog = screen.getByRole("dialog", { name: "Pork sisig" });
    await act(async () => {
      dialog.dispatchEvent(new Event("close"));
    });
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    await act(async () => {});
    expect(opener).toHaveFocus();
  });
});

describe("MenuScreen session cart", () => {
  it("renders an empty cart on the server even when the session has one, then restores it", () => {
    window.sessionStorage.setItem(
      cartStorageKey(SCENE, 7),
      JSON.stringify([{ productId: "p", productName: "Iced tea", unitPriceCentavos: 6000, quantity: 2, note: "", selectedModifiers: [] }]),
    );
    expect(renderToString(screenFor())).toContain("₱0.00");
    renderMenu();
    expect(dock()).toHaveTextContent("₱120.00");
  });

  it("saves to sessionStorage under the scene and menu version, and not to localStorage", () => {
    renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Add Garlic fried rice" }));
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, 7))).toContain("Garlic fried rice");
    expect(window.localStorage.length).toBe(0);
  });

  it("starts empty when the menu version changed", () => {
    const first = renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Add Garlic fried rice" }));
    first.unmount();
    renderMenu({ ...menu, menuVersion: 8 });
    expect(dock()).toHaveTextContent("₱0.00");
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, 7))).toBeNull();
  });
});

describe("MenuScreen menu updates", () => {
  it("offers a reload when the menu changed while the page was in the background", async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response("{}", { status: 200, headers: { ETag: '"8-bbbbbbbb"', "Content-Type": "application/json" } }));
    vi.stubGlobal("fetch", fetchMock);
    renderMenu();
    await act(async () => {
      document.dispatchEvent(new Event("visibilitychange"));
    });
    expect(fetchMock).toHaveBeenCalledWith(`/api/menu/${SCENE}`, expect.objectContaining({ headers: { "If-None-Match": '"7-aaaaaaaa"' } }));
    expect(screen.getByRole("status")).toHaveTextContent("The menu has changed.");
    expect(screen.getByRole("button", { name: "Reload menu" })).toBeInTheDocument();
  });

  it("stays quiet when the menu is unchanged", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status: 304 })));
    renderMenu();
    await act(async () => {
      document.dispatchEvent(new Event("visibilitychange"));
    });
    expect(screen.queryByRole("status")).not.toBeInTheDocument();
  });
});

describe("MenuScreen accessibility structure", () => {
  it("keeps focus order equal to reading order and uses no positive tabindex", () => {
    renderMenu();
    const order = Array.from(document.querySelectorAll<HTMLElement>("button, input, textarea, a[href]")).map(
      (element) => element.getAttribute("aria-label") ?? element.textContent?.trim() ?? "",
    );
    expect(order.findIndex((label) => label === "Search the menu")).toBeLessThan(order.findIndex((label) => label.startsWith("Best sellers")));
    expect(order.findIndex((label) => label.startsWith("Drinks"))).toBeLessThan(order.findIndex((label) => label === "Pork sisig"));
    expect(order.findIndex((label) => label === "Pork sisig")).toBeLessThan(order.findIndex((label) => label.startsWith("View order")));
    expect(document.querySelector("[tabindex]:not([tabindex='0']):not([tabindex='-1'])")).toBeNull();
  });

  it("gives every control a visible focus style and an accessible name", () => {
    renderMenu();
    for (const control of document.querySelectorAll("button, input")) {
      expect(control.className).toContain("qd-focusable");
      expect(control.getAttribute("aria-label") ?? control.textContent ?? "").not.toBe("");
    }
  });

  it("loads a dish photo only from the scene's own image path", () => {
    const foreign = { ...menu.categories[0]!.products[0]!, imageUrl: "https://evil.example/x.png" };
    renderMenu({ ...menu, categories: [{ ...menu.categories[0]!, products: [foreign] }] });
    expect(document.querySelector("img[src*='evil']")).toBeNull();
  });
});

describe("MenuScreen while ordering is paused", () => {
  const PAUSED_MESSAGE = "We're catching up on orders.";

  function pausedMenu(message: string | null = PAUSED_MESSAGE): PublicMenu {
    return { ...menu, ordering: { acceptingOrders: false, message } };
  }

  it("shows the notice in the scrolling menu, with the restaurant's own message", () => {
    renderMenu(pausedMenu());

    const notice = screen.getByRole("status");
    expect(notice).toHaveTextContent("Ordering is paused");
    expect(notice).toHaveTextContent(PAUSED_MESSAGE);
    // The fixed shell stays as it is: the notice belongs to the menu column, not between header and dock.
    expect(notice.closest(".cm-menu")).not.toBeNull();
    expect(screen.getByRole("heading", { level: 2, name: "Best sellers" })).toBeInTheDocument();
  });

  it("shows the fixed sentence when the restaurant left no message", () => {
    renderMenu(pausedMenu(null));

    expect(screen.getByRole("status")).toHaveTextContent("The restaurant has paused new orders. Please ask a staff member for help.");
  });

  it("keeps the whole menu readable but lets nothing be added", () => {
    renderMenu(pausedMenu());

    expect(screen.getByRole("button", { name: "Pork sisig" })).toBeEnabled();
    expect(screen.getByLabelText("Ordering is paused, so Garlic fried rice can't be added")).toBeDisabled();
    expect(screen.queryByRole("button", { name: "Add Garlic fried rice" })).not.toBeInTheDocument();
  });

  it("keeps a cart the diner already filled and says why the way out is closed", () => {
    const open = renderMenu();
    fireEvent.click(screen.getByRole("button", { name: "Add Garlic fried rice" }));
    expect(dock()).toHaveTextContent("1 item");
    open.unmount();

    renderMenu(pausedMenu());

    expect(dock()).toHaveTextContent("1 item");
    expect(within(dock()).getByRole("button", { name: "Ordering paused" })).toBeDisabled();
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, 7))).not.toBeNull();
  });

  it("lets a dish sheet be read, with its add control off", () => {
    renderMenu(pausedMenu());

    fireEvent.click(screen.getByRole("button", { name: "Pork sisig" }));

    const sheet = screen.getByRole("dialog");
    expect(within(sheet).getByRole("button", { name: "Ordering paused" })).toBeDisabled();
    expect(within(sheet).getByText("Ordering is paused, so this dish can’t be added.")).toBeInTheDocument();
  });

  it("offers nothing to tap while the restaurant takes orders", () => {
    renderMenu();

    expect(screen.queryByText("Ordering is paused")).not.toBeInTheDocument();
    expect(within(dock()).getByRole("button", { name: /View order/ })).toBeInTheDocument();
  });
});

describe("MenuScreen restaurant identity", () => {
  const logoUrl = `/api/public/v1/tables/${SCENE}/product-images/0b7e4a52-3c1d-4f6a-9d0e-5a8c2b1f7e90`;

  it("shows the logo beside the name and today's hours under it", () => {
    renderMenu({ ...menu, restaurant: { ...menu.restaurant, logoUrl } });

    const logo = document.querySelector<HTMLImageElement>("img.cm-header__logo");
    expect(logo?.getAttribute("src")).toBe(logoUrl);
    expect(logo?.getAttribute("alt")).toBe("");
    expect(screen.getByText("Dine-in menu · Open until 10:00 PM")).toBeInTheDocument();
  });

  it("shows neither when the restaurant published neither", () => {
    renderMenu({ ...menu, hours: { timeZone: "Asia/Manila", openNow: false, today: [] } });

    expect(document.querySelector("img.cm-header__logo")).toBeNull();
    expect(screen.getByText("Dine-in menu")).toBeInTheDocument();
  });

  it("never loads a logo from anywhere but this scene's image route", () => {
    renderMenu({ ...menu, restaurant: { ...menu.restaurant, logoUrl: "https://evil.example/logo.png" } });

    expect(document.querySelector("img[src*='evil']")).toBeNull();
    expect(document.querySelector("img.cm-header__logo")).toBeNull();
  });
});
