"use client";

import { claimStatusLabel, claimTypeLabel } from "../discounts/discount-view";
import { formatManilaDate, formatManilaDateTime, formatPhp } from "../shared/format";
import { CATEGORY_LABELS } from "../audit/audit-view";
import { STAFF_ROLE_LABELS } from "../../lib/staff-access";
import type { SubjectAccessPack } from "./privacy-view";

interface AccessPackDocumentProps {
  pack: SubjectAccessPack;
  onClose(): void;
}

/**
 * Everything the restaurant holds about one data subject, for the restaurant to print and hand over. It is
 * rendered for the browser's own print dialog, it is produced per request and never stored, and QuickDish
 * sends a diner nothing: the pack is handed over on paper or read on the screen.
 */
export function AccessPackDocument({ pack, onClose }: Readonly<AccessPackDocumentProps>) {
  const years = Math.round(pack.claimEvidenceRetentionDays / 365);
  return (
    <section className="qpv-pack" aria-labelledby="qpv-pack-title">
      <div className="qpv-pack__bar">
        <button type="button" className="qpv-button qpv-button--primary" onClick={() => window.print()}>Print</button>
        <button type="button" className="qpv-button" onClick={onClose}>Close</button>
      </div>

      <article className="qpv-doc">
        <header className="qpv-doc__head">
          <h2 id="qpv-pack-title">What we hold about you</h2>
          <p>{pack.requesterName}</p>
          <p className="qpv-doc__meta">Produced {formatManilaDateTime(pack.generatedAt)} · claim evidence is kept for {years} {years === 1 ? "year" : "years"}</p>
        </header>

        {pack.claims.length > 0 && (
          <section className="qpv-doc__section">
            <h3>Senior Citizen and PWD discounts</h3>
            {pack.claims.map((claim) => (
              <div className="qpv-doc__block" key={claim.claimId}>
                <dl>
                  <div><dt>Benefit</dt><dd>{claimTypeLabel(claim.type)}</dd></div>
                  <div><dt>Decision</dt><dd>{claimStatusLabel(claim.status)}{claim.decidedAt ? ` · ${formatManilaDate(claim.decidedAt)}` : ""}</dd></div>
                  <div><dt>Asked for on</dt><dd>{formatManilaDate(claim.submittedAt)}</dd></div>
                  <div><dt>Identification</dt><dd>{claim.idType} · {claim.idReference ?? claim.idReferenceMasked}</dd></div>
                  <div><dt>Name on file</dt><dd>{claim.customerName ?? "Deleted"}</dd></div>
                  <div><dt>Discount granted</dt><dd>{formatPhp(claim.discountCentavos)}</dd></div>
                  <div><dt>Amount paid</dt><dd>{formatPhp(claim.payableCentavos)}</dd></div>
                  <div>
                    <dt>Privacy notice</dt>
                    <dd>
                      {claim.consent
                        ? `Version ${claim.consent.noticeVersion}, agreed ${formatManilaDate(claim.consent.givenAt)}`
                        : "Taken before this restaurant began recording consent"}
                    </dd>
                  </div>
                </dl>
                {claim.rejectionReason && <p className="qpv-doc__note">Why it was refused: {claim.rejectionReason}</p>}
                {claim.evidencePurgedAt && (
                  <p className="qpv-doc__note">
                    The full name and ID reference were deleted on {formatManilaDate(claim.evidencePurgedAt)} under the retention policy.
                  </p>
                )}
              </div>
            ))}
          </section>
        )}

        {pack.staff && (
          <section className="qpv-doc__section">
            <h3>Your staff record</h3>
            <dl>
              <div><dt>Name</dt><dd>{pack.staff.displayName}</dd></div>
              <div><dt>Email</dt><dd>{pack.staff.email}</dd></div>
              <div><dt>Status</dt><dd>{pack.staff.status === "DEACTIVATED" ? "Access removed" : pack.staff.status === "INVITED" ? "Invited" : "Active"}</dd></div>
              <div><dt>Roles</dt><dd>{pack.staff.roles.map((role) => STAFF_ROLE_LABELS[role]).join(", ")}</dd></div>
              <div><dt>Added on</dt><dd>{formatManilaDate(pack.staff.createdAt)}</dd></div>
              {pack.staff.deactivatedAt && <div><dt>Access removed on</dt><dd>{formatManilaDate(pack.staff.deactivatedAt)}</dd></div>}
            </dl>

            {pack.staff.roleHistory.length > 0 && (
              <>
                <h4>Changes to your access</h4>
                <ul className="qpv-doc__list">
                  {pack.staff.roleHistory.map((change) => (
                    <li key={`${change.action}-${change.changedAt}`}>
                      {formatManilaDate(change.changedAt)} · {change.action.toLowerCase().replace(/_/g, " ")}
                      {change.newRoles ? `: ${change.newRoles.map((role) => STAFF_ROLE_LABELS[role]).join(", ")}` : ""}
                    </li>
                  ))}
                </ul>
              </>
            )}

            {pack.staff.auditSummary.length > 0 && (
              <>
                <h4>What you did, by area</h4>
                <p className="qpv-doc__note">
                  The acts themselves are not listed: a recorded act names other people as well, and this answer is about you.
                </p>
                <ul className="qpv-doc__list">
                  {pack.staff.auditSummary.map((row) => (
                    <li key={row.category}>
                      {CATEGORY_LABELS[row.category]}: {row.rowCount} recorded {row.rowCount === 1 ? "act" : "acts"}, {formatManilaDate(row.earliestAt)} to {formatManilaDate(row.latestAt)}
                    </li>
                  ))}
                </ul>
              </>
            )}
          </section>
        )}

        {pack.claims.length === 0 && pack.staff === null && (
          <p className="qpv-doc__note">We hold no records about you at this restaurant.</p>
        )}
      </article>
    </section>
  );
}
