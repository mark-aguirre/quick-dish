# QuickDish live e2e feature coverage

Feature coverage, not code coverage. Each row is one user-visible feature or action in the staff console or the diner flow. "Spec" is the file under `e2e-live/`; the text after it is the test name (or its prefix).

Run: see `README.md`. Writes need `LIVE_ALLOW_WRITES=1`.

## Menu (products)

| Feature | Covering test |
|---|---|
| Create product | products-crud: create: a product is saved with name, price and category |
| Validation: name and price required | products-crud: create: rejects a product without a name or price |
| Read, search, category filter | products-crud: read: the product persists after reload and is found by search and category filter |
| Edit name and price | products-crud: update: editing name and price is saved |
| Availability toggle | products-crud: update: toggling availability persists |
| Delete product | products-crud: delete / menu-advanced: delete: the product is removed |
| Modifier groups (required, priced options) | menu-advanced: modifier groups: a required group... / ...persist after reload |
| Remove option, add second group, remove group | menu-advanced: modifier groups: an option can be removed... / a group can be removed |
| Stock tracking and low-stock alert | menu-advanced: stock tracking: stock count... / switching tracking off... |
| Chef recommends flag | menu-advanced: chef recommends |
| VAT treatment, Senior/PWD eligibility | menu-advanced: tax treatment |
| Product image upload | menu-advanced: image: a product image can be uploaded |

## Categories

| Feature | Covering test |
|---|---|
| Create category | categories-crud: create: a new category is saved and listed |
| Validation: name required | categories-crud: create: rejects an empty name |
| Read, search, persistence | categories-crud: read |
| Rename | categories-crud: update: renaming a category is saved |
| Hide from guests | categories-crud: update: hiding a category from guests |
| Delete | categories-crud: delete |
| Display order field | categories-advanced: display order: the category form exposes... / ...display order field... moves a category to the front |
| Reorder dialog (move, persist) | categories-advanced: display order: the reorder dialog moves a category up |
| Reorder dialog cancel | categories-advanced: display order: cancelling the reorder dialog |
| Assign kitchen station | categories-advanced: kitchen station: a category can be assigned to a station |
| Move back to default ticket | categories-advanced: kitchen station: ...moved back to the default ticket |

## Tables & QR

| Feature | Covering test |
|---|---|
| Create table with chairs | tables-crud: create: a table is created with the requested number of chairs |
| Validation: table number required | tables-crud: create: rejects a table without a number |
| Read, search, persistence | tables-crud: read: the table persists after reload |
| Chair QR and link controls shown | tables-crud: read: a chair exposes its QR code and ordering link controls |
| Rename table | tables-crud: update: renaming a table is saved |
| Rename chair, disable guest ordering | tables-crud: update: a chair can be renamed... |
| Add chair to existing table | tables-crud: create: a chair can be added to an existing table |
| Take table out of service | tables-crud: delete: taking a table out of service |
| Copy ordering link | tables-qr: copy ordering link |
| Save QR as PNG | tables-qr: save PNG |
| Print QR | tables-qr: print QR |
| Chair order: move, cancel | tables-qr: chair order: moving a chair and cancelling |
| Chair order: save and persist | tables-qr: chair order: a saved chair layout persists |

## Orders

| Feature | Covering test |
|---|---|
| History region, live status, counters | orders: shows the history region... |
| Status filter options | orders: offers every order status in the filter |
| Apply and clear filters | orders: filters apply and Clear filters resets them |
| Date range | orders: date range inputs accept a range |
| Search, empty state | orders: a search with no match |
| A diner order appears in history | diner-tab-flow: orders: the completed round is listed |

## Tabs

| Feature | Covering test |
|---|---|
| Tabs page and open-tab count | discounts-tabs-reports: tabs page explains tab mode... |
| Open tab shows rounds and unpaid balance | diner-tab-flow: tabs: the table's tab is open... |
| Close a tab without payment | diner-tab-flow: tabs: the tab is closed without a payment |
| Settle a tab with a real payment | not covered: needs a real PayMongo payment (user decision) |

## Kitchen

| Feature | Covering test |
|---|---|
| New orders and Preparing columns | kitchen: shows the New orders and Preparing columns |
| Board loads with its board picker and no page errors | kitchen: loads with its board picker and no page errors |
| Live connection status | kitchen: shows live connection status |
| Order type filters | kitchen: order type filters can be switched |
| Search | kitchen: search accepts input... |
| Sound and volume | kitchen: sound can be toggled and volume adjusted |
| Print paper size | kitchen: print paper size can be changed |
| Auto-print | kitchen: auto-print can be toggled |
| New ticket arrives, Start to Preparing | diner-tab-flow: kitchen: the round arrives as a new ticket and Start... |
| Start order is accepted by the API, the Start button gives way to Complete | diner-tab-flow: kitchen: the round arrives as a new ticket and Start... |
| Diner status page shows the round as Preparing | diner-tab-flow: diner: the customer status page reflects Preparing |
| Complete, Undo, Complete | diner-tab-flow: kitchen: Complete shows an Undo toast... |
| Diner status after Complete | not covered: only the Preparing status is asserted on the diner page; Orders asserts the Completed status |

## Order routing by kitchen station

Every row here skips until the feature is deployed to the target environment; see `README.md`.

| Feature | Covering test |
|---|---|
| Station destination: kitchen board, its own board, no ticket | order-routing: station card: each destination is saved and survives a reload |
| A category follows a station, and the option says where its orders go | order-routing: categories: the category follows the station... |
| A product overrides its category's station | order-routing: product form: an override sends the product to the station and persists |
| The board picker offers a separate-board station | order-routing: kitchen board: the board picker offers the station as a board of its own |
| Deleting a station clears the category, the product and the picker | order-routing: delete: the station leaves the category, the product and the board picker |
| An order split across two boards, per-ticket Start and Complete | not covered: needs a real paid order on production (never complete a real payment) |
| A no-ticket-only order completes at release | not covered: needs a real paid order on production (never complete a real payment) |

## Discount claims

| Feature | Covering test |
|---|---|
| Claims list or empty state, refresh | discounts-tabs-reports: discount claims page lists pending claims... |
| Approve or reject a claim | not covered: needs a diner Senior/PWD claim with ID evidence, which cannot be created without real discount data |

## Promotions

| Feature | Covering test |
|---|---|
| Builder shows reward types and sections | promotions-crud: builder shows every reward type and section |
| Validation: schedule dates | promotions-crud: validation: a draft needs schedule dates |
| Validation: name | promotions-crud: validation: a draft needs a name |
| Create percentage draft | promotions-crud: create |
| Read, status tab filter | promotions-crud: read |
| Edit | promotions-crud: update |
| Fixed amount reward | promotions-advanced: fixed amount reward |
| Buy X get Y reward | promotions-advanced: buy X get Y reward |
| Free item reward | promotions-advanced: free item reward |
| Bundle reward | promotions-advanced: bundle reward |
| Promo code, limits, combination | promotions-advanced: promo-code activation, limits and combination |
| Publish (scheduled), pause, resume | promotions-advanced: publish schedules a future promotion... |
| Results view | promotions-advanced: results view opens... |
| Archive (keep or confirm) | promotions-advanced: archive can be kept or confirmed |

## Payments

| Feature | Covering test |
|---|---|
| Four summary cards | payments: shows the four summary cards |
| Date range options | payments: date range offers today, 7 days, 30 days and custom |
| Status filters | payments: status filters can be selected |
| Search empty state, Clear filters | payments: search with no match... |
| Export control | payments: export control is available |
| PayMongo setup state | settings: payment methods section reports the PayMongo setup state |
| Take a real payment | not covered: never complete a real payment (user decision) |

## Reports

| Feature | Covering test |
|---|---|
| Range options and CSV export control | discounts-tabs-reports: reports page exposes every range and CSV export |
| CSV link follows the range / download | reports-csv: the export link follows the selected range |

## Staff

| Feature | Covering test |
|---|---|
| Staff list with roles, status, actions | staff: lists the signed-in administrator... |
| Invite dialog fields, cancel | staff: invite dialog shows email, name and role fields... |
| Send invite | not covered: sends real email (user decision) |
| Resend invite / password reset | not covered: sends real email (user decision) |
| Change role | not covered: sends real email (user decision) |
| Deactivate staff | not covered: sends real email (user decision) |

## Settings

| Feature | Covering test |
|---|---|
| All sections shown | settings: shows every settings section |
| Save disabled until edit | settings: Save changes stays disabled... |
| Ordering mode shown | settings: ordering mode shows both models... |
| Switch ordering mode and back | diner-tab-flow: ordering mode: switches to Table tab / back to Pay per order |
| Pause dialog dismiss | settings: pause dialog can be dismissed |
| Pause and resume ordering | settings: pausing ordering is reflected after reload... |
| Service charge save, remove | settings: service charge is saved and persists... |
| Service charge over 20% rejected | settings: service charge above 20% |
| Business address | settings: business address in Tax and BIR |
| Invalid TIN rejected | settings: an invalid TIN cannot be saved |
| VAT registration choice | settings: Tax and BIR: VAT registration choice |
| Branch code, BIR permit, invoice series | settings: Tax and BIR: branch code... |
| Opening hours add and remove | settings: opening hours: a window can be added... |
| Opening hours persist | settings: opening hours: a saved Monday window persists |
| Kitchen stations add, rename, delete | settings: kitchen stations |
| Logo upload and remove | settings: logo |

## Authentication and navigation

| Feature | Covering test |
|---|---|
| Valid login | auth: signs in with valid credentials... |
| Wrong password | auth: rejects a wrong password |
| Unknown restaurant code | auth: rejects an unknown restaurant code |
| Required fields | auth: requires every field |
| Anonymous redirect | auth: redirects anonymous visitors |
| Restaurant code field | auth: login form accepts the configured restaurant code |
| Session persists | auth: keeps the session across reloads |
| Sign out | auth: signing out ends the session |
| Sidebar links | navigation: sidebar links navigate to each page |

## Diner ordering flow (Table tab mode)

| Feature | Covering test |
|---|---|
| Chair ordering link | diner-tab-flow: chair link: Copy ordering link yields the diner link |
| Add to cart and send round | diner-tab-flow: diner: adds the product and sends the round to the kitchen |
| Kitchen receives round | diner-tab-flow: kitchen (see Kitchen) |
| Pay at PayMongo | not covered: never complete a real payment (user decision) |

## Shift and cash drawer
| Feature | Covering test |
|---|---|
| Shift screen, Z-read panel offered (not taken) | shift-drawer: the shift screen offers the drawer and the Z-read panel... |
| Open a shift with a float | shift-drawer: opening a shift with a float shows the live drawer |
| Money in and out, movement list, drawer totals | shift-drawer: money in and out is listed and moves the expected cash |
| X-read (expected cash) | shift-drawer: the X-read states what the drawer should hold |
| Exact count closes the shift | shift-drawer: an exact count closes the shift with nothing left to approve |
| Skips when a shift is already open | shift-drawer: every test skips; the open shift is never touched |
| Short count needing manager approval, manager override on cashier movements | not covered: needs cashier and manager accounts, and inviting staff sends real email (user decision) |
| Cashier cannot take a Z-read | not covered: needs a cashier account (staff invite sends real email) |
| Take a Z-read | not covered: a Z-read is permanent and locks the business date for the real restaurant |
| Second open shift refused (API 409) | not covered: API-level check that needs a bearer token; the live suite drives the UI only |

## Privacy (Data Privacy Act)
| Feature | Covering test |
|---|---|
| Register page, state and subject filters | privacy-register: shows the register with its state and subject filters |
| Intake form fields and cancel | privacy-register: the intake form lists what can be recorded and can be cancelled |
| Intake refuses an unusable contact, nothing sent | privacy-register: the intake form refuses an unusable contact before anything is sent |
| Diner privacy notice: version, contact, noindex | privacy-notice: the notice names its version, who to contact... |
| Record, verify identity, link claims, access pack, withdraw | not covered: a register row is a legal record that can never be deleted, so it would stay on production |
| Role gates, tenant wall, state machine (API) | not covered: needs staff accounts of several roles and a second restaurant; covered by the local suite |
| Consent box on the checkout discount form, consent cutoff | not covered: needs a cart and a Senior/PWD claim (real discount data), and the cutoff is a settings change |
| Publish the privacy notice | not covered: changes the published notice of the real restaurant and cannot be undone |

## Totals

Covered: 125 of 144 features (87%). Not covered: 19, each listed above with its reason.

