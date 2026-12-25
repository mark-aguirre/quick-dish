---
title: Print a receipt at the counter
category: Orders
roles: [ADMIN, MANAGER, CASHIER]
route: /orders
summary: Read what a print did, send a failed one again, and fall back to the browser when no printer is paired.
keywords: [print, receipt, reprint, printer offline, retry, thermal, print history]
synonyms: [print the receipt, reprint a receipt, printer not working, print again, receipt did not print, retry printing, print copy, give a receipt]
related: [take-a-cash-payment, refund-or-cancel-an-order, take-more-than-one-tender]
---

## What you'll need

- A paid order or a paid share of a tab. A receipt exists once the payment is confirmed.
- A printer paired to this register, if you want it to print directly. Without one the browser's own print dialog opens.

## Steps

1. Select **View receipt** on the order, on the counter screen after a cash payment, or on a paid share in **Tabs**.
2. Check the printer named under the title, with the roll it takes.
3. Select **Print**.
4. Read the state the screen reports: Queued, Printed, Failed or Printer offline.
5. If it says Failed or Printer offline, read the sentence under it and select **Retry**.
6. If no printer is paired, the browser's print dialog opens. Choose the printer there, or save it as a PDF.
7. Check **Print history** at the foot of the receipt to see every copy, who printed it and whether it was a reprint.

## Good to know

- After a cash payment the receipt prints itself on a register with a paired printer. Nobody has to open this dialog.
- The print is recorded before anything is sent. A print that was never recorded was never made, which is why the screen says "We couldn't record this print, so nothing was printed" rather than printing an unrecorded copy.
- The second and every later copy of a receipt is marked **Reprint**, on screen and on the paper.
- Printer offline is not the same as Failed. The register is paired to a real device this browser cannot reach right now, and the document is still printable once the device is back.
- The notice at the foot of the receipt, including the sentence that this is not a BIR-accredited receipt, is printed in full on every roll width. It is never dropped to fit narrow paper.
- A cash receipt kicks the cash drawer when the printer supports it. A kitchen ticket never does.
- Pairing a printer is set up by an administrator or a manager on the **Printers** page.
