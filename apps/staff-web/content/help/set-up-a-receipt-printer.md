---
title: Set up a receipt printer for a register
category: Settings
roles: [ADMIN, MANAGER]
route: /printers
summary: Pair the thermal printer a register prints on, choose its roll width, and prove it works with a test page.
keywords: [printer, thermal, 58mm, 80mm, pair, test page, roll, receipt printer]
synonyms: [add a printer, connect a printer, set up printing, pair a printer, printer settings, configure printer, thermal printer, receipt printer setup, paper width]
related: [set-up-registers, print-a-receipt]
---

## What you'll need

- A register to pair the printer to. A printer belongs to the drawer it prints for, so add the register first.
- The printer plugged into the terminal you are setting up, and the terminal in front of you.
- A name you want staff to read for it, such as "Counter 1 - Epson".

## Steps

1. Open **Printers** in the sidebar.
2. Choose the **Register** this printer prints for.
3. Type a name under **Pair a receipt printer**.
4. Choose the **Paper width**: 58 mm or 80 mm.
5. Select **Choose a device** and pick the printer in the browser's own permission prompt.
6. Select **Print a test page** and check the paper.
7. Select **Save printer**.

## Good to know

- Pairing is a browser permission, granted once per device per origin and only from a click. Do it at the terminal the printer is wired to, not from an office machine.
- QuickDish never stores a serial number or a device path. It keeps the name you typed, the roll width and the transport; the device handle stays in the browser.
- The panel says which connections this browser can reach. A browser with no direct connection offers the browser dialog only.
- Each register prints its receipts on one printer. Pairing a second for the same work is refused, so change the one that is there.
- A register with no paired device still prints, through the browser's own print dialog. That is the declared fallback, not a failure.
- A printer is retired, never deleted. **Retire** takes it out of use and **Put back in use** brings it back.
- The roll width decides how many characters fit on a line: 32 on 58 mm, 48 on 80 mm. A receipt's notice is never trimmed to fit.
