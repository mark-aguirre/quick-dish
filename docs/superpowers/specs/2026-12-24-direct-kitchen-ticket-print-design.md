# Direct Kitchen Ticket Printing

## Intent

Keep the kitchen board visible when a cook selects **Print ticket**. The action should load the ticket in the existing hidden print frame and invoke the browser print flow instead of opening the ticket route in a new tab.

## Goals

- Print the selected order without opening or navigating to another page or tab.
- Preserve the kitchen board's selected station and paper size.
- Serialize manual and automatic print jobs so their dialogs do not overlap.
- Keep the browser's existing print behavior honest: a dialog appears unless the device uses kiosk printing mode.

## Non-goals

- Bypassing browser print security or configuring kiosk mode.
- Changing the ticket layout, printed-ticket tracking, or automatic-print preference.
- Refactoring unrelated kitchen board behavior.

## Constraints

The browser cannot silently print to a physical printer in normal mode. The existing ticket route already supports `autoprint=1`, and the kitchen board already owns a hidden iframe and queue for automatic ticket printing.

## Approaches

- **Selected:** Turn the card's print link into a button that submits the ticket URL to the kitchen board's existing hidden print queue with `autoprint=1`. This preserves the board and reuses the established serialization behavior.
- Navigate the current tab to the ticket route. Rejected because it removes the cook from the active board.
- Open a popup or new tab. Rejected because it is the behavior being removed and can be blocked by the browser.
- Attempt silent browser printing. Rejected because normal browser security does not permit it.

## Design

`OrderTicket` will expose a print-button callback instead of rendering an anchor. `OrderColumn` will pass the selected order to the kitchen board's callback. `KitchenBoard` will build the route with the active station, paper size, and `autoprint=1`, then enqueue it through the same print queue used for new-order auto-printing. The hidden iframe will load the ticket and the ticket route will call `window.print()` once its data is ready.

Tests will verify that the card exposes a button rather than a new-tab link, that clicking it loads an autoprint URL in the hidden frame, and that the browser flow no longer waits for a new page.
