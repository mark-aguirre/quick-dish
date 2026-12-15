# 08 FAQ

**Does the diner need an app or an account?**
No. They scan the QR code and use the web app in their phone browser.

**Where does the money go?**
Into the restaurant's own PayMongo account. QuickDish never holds diner funds.

**Which payment methods work?**
GCash, Maya, cards and QR Ph, limited to what the restaurant's PayMongo account supports and what the restaurant enabled in Settings.

**What if the diner closes the browser after paying?**
Nothing is lost. The order is confirmed by the provider's webhook, not by the browser. The status page still shows it.

**When does the kitchen see an order?**
Only after payment is confirmed. Unpaid orders never appear.

**What are the kitchen steps?**
Two taps: **Start order**, then **Complete order**. Completion has a six-second Undo.

**Can several people at one table pay separately?**
Yes. Each payment is its own order, and chair QR codes let each person order from their seat.

**There is no running table bill?**
Correct. V1 has no tab.

**What if a QR code is lost or leaked?**
An administrator regenerates the token in Tables. The old code stops working.

**How do I stop taking orders during a rush?**
Use **Pause** in Settings. The menu stays visible, orders already being paid are unaffected.

**Do opening hours close ordering automatically?**
No. They are shown for information. Use Pause.

**Can a restaurant run its own discounts?**
Yes: percentage, fixed amount, buy X get Y, free item, bundles, one promo code, happy hours and minimum-spend offers.

**Can a Senior Citizen or PWD get both their statutory discount and a promotion?**
No. QuickDish picks whichever leaves the lower payable and records why. A tie goes to the statutory benefit. Reward and bundle deals keep their price and the benefit applies to the other eligible items.

**Why does a Senior/PWD order need admin approval?**
The statutory benefit requires accepted proof of eligibility. An administrator compares the presented ID with the claim before payment starts. QuickDish stores no ID photo.

**How does a refund work?**
An administrator cancels the order, or refunds in full, by amount, or by line units. The status page tells the diner what went back and why. Some rails require the diner to claim the money through a link.

**Can the kitchen refund?**
No. Cancels and refunds are `ADMIN` only.

**How does a new staff member get access?**
An administrator invites them by email and role. They set their own password from a single-use link.

**How quickly does deactivation take effect?**
On the member's very next request.

**Can a restaurant have multiple branches?**
Not in V1.

**Does QuickDish issue BIR receipts?**
No. Menu prices are final VAT-inclusive prices.

**Is it production ready for statutory discounts?**
Implemented, but production launch requires accounting and legal sign-off.

**How is a new restaurant created?**
Through self-service `/signup`, or by the operator through the internal API, which also stores its PayMongo key.
