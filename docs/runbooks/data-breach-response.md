# Data Breach Response

| Field | Value |
|---|---|
| Application | QuickDish |
| Scope | A personal data breach affecting a restaurant's QuickDish data |
| Clock | 72 hours to notify the National Privacy Commission and the affected data subjects |
| Status | Implemented as a procedure; every notification is filed by a named human |

> Never put a claimant's name, an identification number, a requester's contact, a password, a token, an encryption key or a ciphertext in a ticket, a chat message, a screenshot or a log line. A breach report that leaks the data it is about is a second breach.

## Overview

Contain first, then count, then notify. The steps are in that order below, and the paperwork is underneath them on purpose.

The data this procedure exists for is the full name and the government identification number on a Senior Citizen or PWD card, which RA 10173 §3(l) makes **sensitive personal information**. A breach of sensitive personal information that is likely to give rise to a real risk of serious harm is the one that has to be notified, and the clock on it is **72 hours from knowledge of the breach**.

## Purpose

- **Problem it solves:** Containing, assessing and notifying a personal data breach inside the window the Act allows, without destroying the evidence of what happened.
- **Who should use this:** Whoever is on call, the restaurant's Data Protection Officer, and the restaurant owner.
- **Expected result:** The exposure stopped, the facts preserved, a decision recorded, and a notification filed or a documented reason it was not required.

## Prerequisites

- [ ] The Data Protection Officer's name, email and phone are current in **Settings → Privacy and data retention**.
- [ ] The person on call can reach the Data Protection Officer and the owner out of hours.
- [ ] The breach register exists and is writable by the Data Protection Officer.
- [ ] Database and object-storage backups are verified; see [the backup and restore runbook](backup-restore.md).

## Expected Flow

```text
Something is noticed  →  contain it  →  preserve the evidence  →  assess what was involved
                                                              →  sensitive data, real risk of serious harm?
                                                                   yes → notify the NPC and the data subjects within 72 hours
                                                                   no  → record the assessment and why it was not notifiable
                                                              →  post-incident review
```

## Steps

### 1. Contain it, now

Do these before anything else, and before writing anything down.

1. **Cut the access.** Deactivate the staff account, revoke the credential or take the exposed component off the network. Deactivating a member in **Staff** ends their sessions; it does not delete anything.
2. **Rotate what leaked.** If an API credential, a database password or a master key may have been exposed, rotate it. If the credential master-key ring is involved, treat every restaurant as affected until proven otherwise: one key version seals every claim of every tenant.
3. **Stop the bleeding without stopping the restaurant.** Pausing ordering from **Settings** stops new orders while leaving the menu readable, which is almost always better than taking the system down.
4. **Do not delete anything.** Not a row, not a log, not a container. Deleting the evidence is how an incident becomes an unprovable one.
5. **Do not run the retention sweep differently, and do not lower a retention period.** A purge during an investigation destroys the very records that show what was exposed.

### 2. Preserve the evidence

An investigator looks in three places first. Capture all three before they roll over.

| Where | What it answers |
|---|---|
| `audit_events` | Who did what, under which roles, with which manager approval, and when. It is append-only and nothing in the product deletes a row |
| The API's structured logs | Which requests reached what, with the request id that ties a line to an act. They carry no name, no identification number and no ciphertext by design |
| `claim_consents` and `data_subject_requests` | Which claims carry an acknowledgement, and every request about personal data with how it was answered |

1. Export the relevant window of the audit log from **Audit log**, or copy the rows out of `audit_events` with their `request_id`.
2. Copy the API logs for the same window out of the container before it is restarted or rotated.
3. Take a database snapshot if the incident involves stored data, following the backup runbook.
4. Record the exact instant the restaurant became aware. The 72 hours runs from knowledge, not from the breach.

### 3. Assess what was involved

Answer these in order. The first two decide everything else.

1. **Was personal data involved at all?** An outage, a failed deploy or a corrupted menu is not a personal data breach. A payment failure is not one either: QuickDish stores no card data and no raw provider payload.
2. **Was sensitive personal information involved?** For QuickDish that means the encrypted claim evidence, or anything derived from it: the access pack, a claim's decrypted name, a correction value. The masked reference, the benefit kind and the decision are sensitive but of low identifiability on their own.
3. **Was it readable?** Claim evidence is sealed with AES-GCM under a versioned master key with claim-bound authenticated context. Ciphertext taken without the key ring is not an exposure of its contents, and that distinction belongs in the assessment in writing.
4. **How many people?** Count distinct data subjects, not rows. A diner appears once per claim.
5. **What is the harm?** A full name with a government identification number supports identity fraud, which is the "real risk of serious harm" the Act is about. Say so plainly rather than grading it.
6. **Who else was touched?** Staff names and emails, the access history, and requester contacts are personal data too, and a breach of them is assessed the same way.

### 4. Decide, and record the decision

The Data Protection Officer decides whether to notify; the owner is told either way. Both are named in the register.

Notify the National Privacy Commission and the affected data subjects when **all three** are true:

- sensitive personal information, or information that would enable identity fraud, was involved;
- there is reason to believe it was acquired by an unauthorised person; and
- the exposure is likely to give rise to a real risk of serious harm to the affected data subject.

When one of them is not true, the assessment is still written down, with the reason, and kept in the register. "We decided not to notify" with no recorded basis is indistinguishable from not having looked.

### 5. Notify within 72 hours

1. File with the NPC through its own channel. QuickDish files nothing automatically.
2. The notification states, at minimum:

   - [ ] the nature of the breach, and when it happened and was discovered;
   - [ ] the kinds of personal data involved, and whether sensitive personal information was among them;
   - [ ] the approximate number of data subjects affected;
   - [ ] what has been done to contain it and what is being done to recover;
   - [ ] the measures taken to reduce the harm to the people affected;
   - [ ] the name and contact details of the Data Protection Officer.

3. Notify the affected data subjects. For a diner, QuickDish holds no email or phone, so the restaurant reaches them the way it holds the contact: in person, by the number on a reservation, or by a public notice at the restaurant when there is no other route. Say so in the filing rather than implying the people were reached.
4. Never put the identification number, the claimant's name or a ciphertext in the notification. Describe the categories.
5. If the 72 hours cannot be met, file what is known inside the window and say what is still being established. A late complete filing is worse than a timely partial one.

### 6. Record it in the breach register

One row per incident, kept by the Data Protection Officer, whether or not it was notifiable.

| Column | What it holds |
|---|---|
| Reference | The restaurant's own incident reference |
| Discovered at | The instant the restaurant became aware, which starts the clock |
| Occurred at | When the exposure began, as far as it is known |
| What happened | A factual description with no personal data in it |
| Data categories | Which of the rows in the privacy program's data map were involved |
| Data subjects | The count, and whether diners, staff or both |
| Sensitive | Yes or no, and the basis |
| Containment | What was done, and when |
| Decision | Notified or not, who decided, and on what basis |
| Filed at | When the NPC was notified, and when the data subjects were |
| Review | The date of the post-incident review, and what changed because of it |

### 7. Review it afterwards

1. Hold the review within two weeks, with the Data Protection Officer, the owner and whoever was on call.
2. Establish what let it happen, not who. A breach that is somebody's fault is still a control that was missing.
3. Decide one change that would have prevented it, and one that would have shortened the time to notice it.
4. Record both in the register, and update this runbook or the privacy program if the procedure itself was the gap.

## Validation

| Check | Expected result |
|---|---|
| The DPO contact in Settings | Current, and reachable out of hours |
| An audit export for an arbitrary window | Succeeds, and names actors and their roles at the time |
| The API logs for the same window | Contain no claimant name, identification number or ciphertext |
| A test deactivation in **Staff** | Ends that member's sessions and deletes nothing |
| The breach register | Exists, and has a row for every incident including the ones not notified |
| A tabletop run of this runbook | Containment reached inside an hour, assessment inside a day, well within 72 hours |

## Troubleshooting

### It is unclear whether personal data was involved

Treat it as if it was until the assessment says otherwise, and start the clock from the moment it was noticed. Containment costs little; a clock started late cannot be restarted.

### The exposed data was encrypted

Record which key version sealed it and whether that key ring could have been reached by the same route. Ciphertext without the key is not an exposure of its contents, and saying so with the key version named is a complete answer. Ciphertext *and* the key ring is an exposure of everything that key version sealed, which is every claim of every restaurant on that deployment.

### A data subject asks what happened to their record

Record it as a data-subject request in **Privacy**, verify who they are, and answer from the register. Do not answer out of band: an answer with no recorded identity check is the failure mode this whole program exists to prevent.

## Known Issues / Limitations

- QuickDish files nothing with the NPC and emails no diner. Every notification is a form a named human submits.
- A diner cannot be contacted by the product: QuickDish holds no email or phone for them, by design. Reaching them is the restaurant's own problem and the filing has to say how it was done.
- `audit_events` is never purged, so the trail is always available for an investigation. The flip side is that it is itself personal data about staff, which a breach assessment has to include.
- There is no intrusion detection and no alerting on anomalous reads. Discovery depends on somebody noticing, which is why the audit log and the request register are the first places to look.

## References

- Republic Act 10173, the Data Privacy Act of 2012, and its Implementing Rules and Regulations
- NPC Circular 16-03 on personal data breach management
- [The Data Privacy Act program runbook](data-privacy-program.md)
- [The backup and restore runbook](backup-restore.md)
- [The statutory discounts runbook](statutory-discounts.md)

## Change History

| Date | Version | Author | Changes |
|---|---|---|---|
| 2026-12-12 | 1.0 | QuickDish team | Initial breach procedure: containment first, the three places an investigator looks, the assessment, the 72-hour clock, the notification checklist, the breach register and the post-incident review |
