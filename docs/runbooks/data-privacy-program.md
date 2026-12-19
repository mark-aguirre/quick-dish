# Data Privacy Act Program (RA 10173)

| Field | Value |
|---|---|
| Application | QuickDish |
| Scope | The restaurant's privacy notice, consent record, retention periods and data-subject requests |
| Notice version | `QUICKDISH_PRIVACY_NOTICE_1.0` |
| Status | Implemented; the retention default and floor require named accounting and legal approval |

> Never put a claimant's name, an identification number, a requester's contact, a password, a token or an encryption key in this document, in a ticket, in a screenshot or in a log.

## Overview

QuickDish collects almost nothing about a diner. The one thing it does collect is the most sensitive thing in the product: the full name and the government identification number on a Senior Citizen or PWD card. Under RA 10173 §3(l) a government-issued identifier and a person's age or health status are **sensitive personal information**, which is the class the Act regulates most tightly and the class a breach has to be notified for.

This runbook is the standing program around that data: who the controller is, who the Data Protection Officer is, what the diner is told, what they agree to, how long each record is kept, and how a request about that data is answered. The incident procedure is a separate document, [the data breach response runbook](data-breach-response.md), so nobody containing a breach at two in the morning has to scroll past registration thresholds to reach the containment steps.

### What personal data exists, and where

| Where | What | Class | Kept for |
|---|---|---|---|
| `statutory_claims` encrypted columns | The claimant's full name and identification number | Sensitive | The claim evidence period, then destroyed in place |
| `statutory_claims.id_reference_masked`, `id_type`, `claim_type` | Last digits, card kind, benefit kind | Sensitive, low identifiability | For ever. This is the BIR register |
| `claim_consents` | Which notice version was shown, and that it was agreed to | None on its own | With the claim |
| `staff_users.email`, `display_name` | A team member's identity | Personal | Until erased, once the member is deactivated |
| `staff_change_events` | Who changed whose access | Personal | The staff access history period |
| `data_subject_requests` | Who asked, and what was done | Personal (the contact) | The contact goes on the request period; the dates and the outcome stay |
| `audit_events`, `shifts`, `cash_movements` | Who did what | Personal | Ten years. Nothing deletes an audit row |
| `receipts`, `payments`, `orders`, `calculation_snapshots`, `z_reads` | The transaction | None | For ever. Nothing in this program deletes any of them |

A receipt carries no claimant name: the staff copy reads it live from the claim, so a purge changes a rendering and never a stored document. A diner's data exists only where a statutory claim exists, which is what makes "what do you hold about me" an answerable question.

### The rule that decides everything else

**A purge destroys the identity and keeps the transaction.** The claim's benefit kind, masked reference, decision, actor and every centavo stay for ever, because they are the register a BIR examiner reads to test a claimed deduction under RA 9994. The full name and the full identification number go, because they were collected to verify a card at the counter and nothing in tax law requires them a decade later.

## Purpose

- **Problem it solves:** Meeting RA 10173 for the sensitive personal information a Senior Citizen or PWD discount requires, without destroying the tax records the same discount depends on.
- **Who should use this:** The restaurant's owner or administrator, its Data Protection Officer, and whoever operates QuickDish on its behalf.
- **Expected result:** A published notice, a consent record on every claim, periods that enforce themselves, and a register that shows every request was answered.

## Prerequisites

- [ ] Confirm in writing that the **restaurant** is the personal information controller and that whoever hosts QuickDish is its personal information processor.
- [ ] Put a written processing agreement in place with that processor, as §44 of the Act's IRR requires of a controller.
- [ ] Designate a Data Protection Officer and record their name, email and phone in **Settings → Privacy and data retention**.
- [ ] Decide whether the restaurant has to register with the National Privacy Commission, and record the registration number if it does.
- [ ] Obtain named accounting and legal approval of the claim evidence retention period before go-live.
- [ ] Give the `ADMIN` role only to the people who may answer a data-subject request, read a claim's evidence or erase a team member.

## Configuration

Everything below is per restaurant, saved from **Settings → Privacy and data retention**, and bounded by the database as well as by the screen.

| Setting | Default | Range | What it does |
|---|---|---|---|
| Senior and PWD evidence | 1825 days | 1216 to 3650 | How long a granted claim's name and identification number are kept |
| Staff access history | 1095 days | 365 to 3650 | How long the record of who changed whose access is kept |
| Request contacts | 1095 days | 365 to 3650 | How long a closed request's requester contact is kept |
| DPO name, email, phone | None | — | Published in the notice. A name and an email are required to publish |
| NPC registration number | None | — | The restaurant's own number, if it is registered |
| Consent cutoff | Seven days after the release | Up to 30 days ahead | From when a claim must carry an acknowledgement |
| Audit trail | Ten years | Not configurable | Stated, not enforced by a job. No code deletes an audit row |

### Why the floors are what they are

- **1216 days on claim evidence.** The period is counted from the end of the Manila calendar year the claim was submitted in, not from the day the diner ate, because tax periods are years. From that anchor, 1216 days is the shortest period that cannot expire before the NIRC §203 assessment window on that taxable year closes on 15 April of year + 4. A three-year floor measured the same way lands inside that window.
- **1825 days as the default.** Five years sits between the §203 assessment window and the ten-year preservation period of RR 17-2013, which is the band an accountant will defend.
- **90 days on an ungranted claim.** A `REJECTED` or `CANCELLED` claim granted no discount, so it supports no deduction and is not tax evidence. Its evidence is destroyed 90 days after it was submitted, under a non-configurable constant, because keeping the identity of a refused claimant for five years is the clearest possible case of holding sensitive data with no purpose.
- **The floors are in the database.** A settings screen is not where a statutory minimum should be enforceable and editable by the same person, so a direct `update restaurants set ...` is refused too.

## Expected Flow

```text
Publish the notice  →  diner reads it at checkout and on the claim form
                    →  diner ticks the acknowledgement  →  claim_consents row, in the claim's transaction
                                                        →  claim decided, calculation frozen

Every six hours     →  retention sweep  →  evidence past its period nulled in place, CLAIM_EVIDENCE_PURGED recorded
                                        →  staff change events past their period deleted
                                        →  closed request contacts past their period nulled

Somebody asks       →  record the request  →  verify who they are  →  answer it, or refuse it with a reason
```

## Steps

### 1. Publish the privacy notice

1. Sign in as an administrator and open **Settings**.
2. In **Privacy and data retention**, enter the Data Protection Officer's name, email and phone.
3. Select **Save changes**.
4. Select **Publish the notice**. Publishing with no DPO name and email is refused: a notice that names nobody to contact answers no data subject.
5. Open a table's checkout page and follow **Privacy notice**. Confirm it names the restaurant, the retention period in years and the DPO contact.

The notice text ships with QuickDish as one versioned, legally reviewable document, rendered with the restaurant's own name, DPO block and retention period. A restaurant does not author its own legal text, and the version a consent record names can always be reproduced from the release it shipped in.

**An unpublished notice never blocks a discount.** With no published version the diner is shown the same text with "ask our staff" in place of the DPO block, the consent record states the version actually displayed, and the settings screen carries the warning until it is published. Refusing a Senior Citizen or PWD discount because the restaurant has not pressed a button would deny a statutory entitlement to the exact people the notice is about.

### 2. Check the consent record

1. Open **Settings → Privacy and data retention**.
2. Read the counter at the foot of the card.
3. A count of claims taken before the restaurant began recording consent is the size of its pre-program history. **Nothing is backfilled**: nobody was asked, and recording that they were would be an invention.
4. Expect that count to stop growing once the consent cutoff passes. After it, a claim with no acknowledgement is refused with `urn:quickdish:problem:consent-required`.

A counter order records the same acknowledgement as a counter attestation naming the cashier, because the cashier is already checking the physical card. The channel is derived from the order, never from the request body, so a browser cannot claim to be a counter and a counter cannot claim to be a browser.

### 3. Set the retention periods

1. Open **Settings → Privacy and data retention**.
2. Enter each period in days. The screen states the range and what each one destroys.
3. Select **Save changes**. A period outside its range is refused by the form, by the service and by the database.
4. **Lowering a period is one-way.** It takes effect on the next sweep and can make records deletable immediately; nothing clears a purge and nothing brings the evidence back. Raising a period never resurrects anything.

### 4. Answer a data-subject request

The register is at **Privacy**, and it is the administrator's screen alone.

1. Select **Record a request**: who it is about, what they asked for, how it arrived, the name they gave, and where the answer should be sent. The contact is stored encrypted and read back only as a mask.
2. **Verify who is asking**, and say how you checked. Nothing can be answered before this is recorded: fulfilling an access request for somebody who turns out not to be the data subject *is* the breach.
3. For a diner, search their claims by the last digits of the card in their hand, the benefit kind and a date range, and link the ones they identify. Nothing in the product searches across restaurants: a diner who ate at two QuickDish restaurants has to ask each.
4. Answer the request:

   | They asked | What you do |
   |---|---|
   | Tell me what you hold | Print the access pack and hand it over. QuickDish sends a diner nothing, by design |
   | Correct my name | The name is rewritten on the claim. The previous value is never kept in clear |
   | Correct my ID number | The number the counter accepted stays, and the corrected number is recorded against the claim. That number is the evidence the discount was lawful; rewriting it would restate the basis of a filed deduction |
   | Delete what you hold | If every linked claim is past its date, the evidence goes now. If any is not, refuse with **Tax law still requires the records** — the register stores the date it goes automatically, and the reply names that date |
   | A team member's own record | Print their profile, their role history and a count of their recorded acts by area. The acts themselves are not listed: a recorded act names other people too |
   | Erase a team member | Only once they are deactivated, and never the last administrator. Their name and email are replaced and their password cleared; every shift, receipt and audit row keeps pointing at them |

5. A request that was withdrawn is closed as withdrawn. A requester who will not identify themselves is refused with **The requester could not be identified**, which is the lawful outcome and one a register has to be able to record.
6. QuickDish answers within **15 days**. That is this product's own service level, not a statutory deadline; the Act requires action within a reasonable period.

Nothing changes a closed request. A requester who was answered was answered, and a register whose closed rows can be tidied up afterwards is not a register. A request that comes back is a new row.

### 5. Register with the National Privacy Commission, if required

1. Read the NPC's current registration circular. The published criteria turn on the number of employees, on processing sensitive personal information about a large number of individuals, and on processing that is likely to pose a risk to rights and freedoms. **Confirm the current thresholds against the NPC itself before relying on this paragraph.**
2. Count sensitive personal information the way the Act defines it, which for QuickDish is the number of distinct people who have claimed a Senior Citizen or PWD discount. The statutory discounts report gives the claim counts for a period; the Privacy card gives the count of claims whose evidence is already destroyed.
3. Register through the NPC's own portal. QuickDish files nothing on a restaurant's behalf.
4. Record the registration number in **Settings → Privacy and data retention**.

### 6. Close the launch sign-off

This replaces the open item the statutory discounts runbook has carried since launch, "the production retention period for encrypted claim evidence requires legal approval". The period now has a default, a floor the settings screen cannot go below, a sweep that enforces it and this document to explain it. What remains is a signature.

- [ ] The accountant confirms the claim evidence period against the restaurant's own BIR preservation obligations.
- [ ] Counsel confirms the 1216-day floor and the 90-day period for ungranted claims.
- [ ] The Data Protection Officer confirms the published notice text and the DPO block.
- [ ] The owner records who approved each of the three, and on what date, in the change history below.

## Validation

| Check | Expected result |
|---|---|
| Publish with no DPO contact | Refused; the screen asks for a name and an email |
| Published notice | The diner's notice page names the restaurant, the period in years and the DPO |
| Claim before the consent cutoff with no acknowledgement | Accepted, recorded as pre-program, and counted in Settings |
| Claim after the cutoff with no acknowledgement | `400 consent-required`; nothing is created |
| Retention period of 30 days, or of 4000 days | Refused by the form and by the database |
| Sweep over a claim past its period | The six evidence columns are null, `evidence_purged_at` is stamped, and one `CLAIM_EVIDENCE_PURGED` row exists with `source = 'SYSTEM'` and no actor |
| The same claim afterwards | Benefit kind, masked reference, decision and every amount unchanged |
| Staff receipt copy of a purged claim | Renders with no claimant line, and nothing fails |
| Fulfilment before an identity check | `409 dsr-identity-unverified`, and the attempt is logged |
| Deletion inside the retention floor | `409 dsr-not-purgeable`, naming the earliest date the evidence goes |
| A closed request | Cannot be changed by anything |
| Another restaurant's request or claim | `404` |

### Verification commands

```powershell
pnpm lint
pnpm typecheck
pnpm test
pnpm check:api
.\services\api\mvnw.cmd -f services/api/pom.xml verify
```

The PostgreSQL integration tests are the authoritative ones: they are what prove the purge shape, the replaced claim trigger and the terminal-request trigger behave as this document says.

## Troubleshooting

### Nothing is being purged

**Symptoms:** Claims past their period still carry evidence.

1. Confirm the API is running: the sweep is a scheduled job inside it, not a cron entry.
2. Check the API log for the retention job's own `ERROR` lines, which name the restaurant and the exception class and nothing else. A failure on one restaurant is logged and the pass continues with the next.
3. Confirm the period: it is counted from the end of the Manila year the claim was submitted in, so a claim from December 2026 at 1825 days is not due until 2032.
4. Confirm the claim is `VERIFIED`, `REJECTED` or `CANCELLED`. A `PENDING` claim is never purge-eligible.

### A diner says they never agreed to anything

1. Open the claim in **Discount claims** and read the date it was submitted.
2. Compare it with the consent cutoff in **Settings**. A claim taken before it carries no acknowledgement, and the count on that card is the size of that history.
3. If the claim is still pending, reject it with a reason naming the withdrawal. That restores the restaurant promotion in full and leaves the order payable, and the evidence then falls under the 90-day period.
4. If the claim was granted, the basis for keeping the evidence is no longer consent but a legal obligation. Record the withdrawal as a request, and refuse the deletion with **Tax law still requires the records** and the date.

### An access pack will not render

**Symptoms:** The pack fails with a service error.

1. Do not retry in a loop. Nothing partial is rendered on purpose.
2. Check the API log for the claim id and key version it names. It never logs the ciphertext.
3. A decryption failure means the key ring the evidence was sealed with is not the ring the API is running with. Treat it as a configuration incident, not a data-subject problem, and answer the requester with the retained fields while it is investigated.

## Known Issues / Limitations

- There is no diner-facing portal and no diner account. A diner has no identity in QuickDish by design, so a self-service portal would have to invent an account system to protect data an anonymous product deliberately does not link to a person. Requests arrive at the restaurant and staff record them.
- QuickDish sends a diner no email. An access pack is printed and handed over, or read on the screen.
- The notice is English only. A Filipino-language version is a named follow-on and has the strongest claim on the next release.
- `audit_events` is never purged. Its ten-year period is stated here and on the settings screen, and no code deletes a row: the trail is the first thing an examination reads, and a purge path nobody can exercise against genuinely aged data is a liability that only ever fires in production.
- There is no cookie or analytics consent banner, because neither web app sets a non-essential cookie or loads a third-party script. That is why the banner is unnecessary rather than skipped.
- Key rotation and re-encryption are not part of this program. The envelope and its key ring ship already; rotating them is an operational change with a design of its own.
- NPC registration and breach notification are forms a named human submits. QuickDish automates neither.
- There is no multi-factor authentication or session list for staff. That is tracked separately as its own gap.

## References

- Republic Act 10173, the Data Privacy Act of 2012, and its Implementing Rules and Regulations
- NPC Advisory 2017-01 on designating a Data Protection Officer
- NIRC §203 on the assessment window, and RR 17-2013 on preserving books of account
- [The data breach response runbook](data-breach-response.md)
- [The statutory discounts runbook](statutory-discounts.md)
- `services/api/src/main/resources/db/migration/V37__privacy_program.sql`
- `.agents/tasks/pos-gaps/design-p4.md`

## Change History

| Date | Version | Author | Changes |
|---|---|---|---|
| 2026-12-12 | 1.0 | QuickDish team | Initial program: controller and processor split, DPO and notice publication, the three retention periods and their floors, the consent record, the data-subject request procedure, and the launch sign-off that closes the statutory-discount retention item |
