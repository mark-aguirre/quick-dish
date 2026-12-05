Restaurant Discount & Promotion Rules in the Philippines
Recommended Business Rules for QuickDish

Since you're developing QuickDish, I'll focus on restaurant discount rules, including merchant-created promotions, Senior Citizen discounts, PWD discounts, VAT exemptions, and mixed-group orders.

These rules are based on Philippine regulations, particularly RA 9994, RA 10754, and BIR guidance.

1. Senior Citizen Discount Rules
#	Rule	DescriptionSC-01	Age eligibility	Customer must be at least 60 years old and meet statutory eligibility requirements.
SC-02	Mandatory discount	Eligible restaurant purchases receive a 20% discount.
SC-03	VAT exemption	Eligible purchases are exempt from 12% VAT when applicable.
SC-04	Personal consumption	Discount applies only to food and beverages intended for the senior citizen's consumption.
SC-05	Identification	Customer must provide acceptable proof of eligibility.
SC-06	Mixed group	Discount applies only to the eligible senior citizen's portion.
SC-07	Multiple seniors	Each eligible senior citizen may receive the applicable benefit on their own consumption.
SC-08	Merchant promotion	Customer can choose the more favorable applicable promotion or statutory benefit.
SC-09	No double discount	Merchant promotional and statutory discounts generally cannot be stacked on the same purchase.
SC-10	Online ordering	Statutory benefits must also be supported for eligible online purchases.

Sources:

2. PWD Discount Rules
#	Rule	DescriptionPWD-01	Eligibility	Customer must qualify as a person with disability under Philippine law.
PWD-02	Mandatory discount	Eligible restaurant purchases receive a 20% discount.
PWD-03	VAT exemption	Eligible purchases are VAT-exempt when applicable.
PWD-04	Identification	Customer must present acceptable proof of PWD eligibility.
PWD-05	Personal consumption	Discount applies to eligible purchases for the PWD's own use or consumption.
PWD-06	Mixed group	Only the eligible PWD's portion receives the statutory benefit.
PWD-07	Merchant promotion	Customer may choose the more favorable applicable discount.
PWD-08	No double discount	PWD and merchant promotional discounts generally cannot be combined.
PWD-09	Senior and PWD	A customer qualifying under both categories receives only one statutory 20% discount.
PWD-10	Online ordering	Eligible PWD purchases must receive applicable statutory benefits online.

Sources:

3. Merchant-Created Promotion Rules

These are recommended configurable business rules, not universally mandated legal requirements.

#	Rule	DescriptionPR-01	Percentage discount	Merchant can offer 10%, 20%, 30%, etc.
PR-02	Fixed discount	Merchant can offer ₱50, ₱100, etc.
PR-03	Minimum purchase	Promotion requires a minimum eligible order amount.
PR-04	Maximum discount	Merchant can configure a maximum discount amount.
PR-05	Start and end dates	Promotion is valid only during its configured period.
PR-06	Specific products	Promotion applies only to selected menu items.
PR-07	Specific categories	Promotion applies to selected menu categories.
PR-08	Order-wide promotion	Promotion applies to the eligible order subtotal.
PR-09	Usage limit	Merchant can limit total redemptions.
PR-10	Customer usage limit	Merchant can limit redemption frequency per customer.
PR-11	Promo stacking	Merchant can configure whether compatible promotions can be combined.
PR-12	Senior/PWD eligibility	Senior/PWD customers must retain access to their statutory discount alternative.
PR-13	Best discount	QuickDish should compare applicable discounts and identify the most favorable option.
PR-14	Automatic promotion	Eligible promotions can be applied automatically.
PR-15	Promo code	Promotions can require a valid code.
PR-16	Buy One, Get One	Merchant can configure BOGO promotions.
PR-17	Bundle promotion	Merchant can offer discounted combinations of items.
PR-18	Happy hour	Promotion applies during configured hours.
PR-19	Promotion exclusion	Merchant can exclude specific products from voluntary promotions, subject to applicable law.
PR-20	Promotion cancellation	Merchant can deactivate promotions prospectively, subject to advertised terms and consumer protection requirements.

Important: A merchant cannot use promotional terms to eliminate a customer's statutory Senior/PWD entitlement.

4. Discount Combination Rules
Scenario	RuleRegular customer + merchant promo	Apply eligible merchant promotion.
Senior + merchant promo	Compare the promo with the statutory senior benefit.
PWD + merchant promo	Compare the promo with the statutory PWD benefit.
Senior + PWD status	Apply only one statutory discount.
Two merchant promotions	Follow merchant-configured stacking rules.
Senior + two merchant promotions	Compare the eligible promotional outcome with the statutory alternative.
Senior + regular customer	Apply statutory benefits only to the senior's eligible consumption.
PWD + regular customer	Apply statutory benefits only to the PWD's eligible consumption.
Senior + PWD customer	Each receives the applicable benefit on their respective eligible consumption.
Multiple senior customers	Calculate each person's eligible benefit.

The statutory no-double-discount and more-favorable-discount principles are supported by BIR guidance.

5. VAT and Calculation Rules
#	Rule	DescriptionTAX-01	VAT-inclusive pricing	Determine whether the listed price includes VAT.
TAX-02	Senior VAT exemption	Remove applicable VAT from the eligible senior purchase.
TAX-03	PWD VAT exemption	Remove applicable VAT from the eligible PWD purchase.
TAX-04	Discount base	Calculate the statutory 20% discount using the VAT-exclusive eligible amount.
TAX-05	Noneligible items	Do not extend statutory benefits to noneligible purchases.
TAX-06	Mixed orders	Separate eligible and noneligible portions for tax calculation.
TAX-07	Promo comparison	Compare final payable amounts, accounting for applicable VAT treatment.
TAX-08	Receipt breakdown	Record discounts and VAT-exempt sales separately as required.
TAX-09	Rounding	Use consistent decimal precision and compliant invoice rounding.
TAX-10	Audit records	Preserve sufficient calculation details to support tax reporting and verification.

Sources:

6. Group Dining Rules

These rules are especially relevant to QuickDish because you're implementing table-level and chair-level QR ordering.

#	Scenario	Recommended behaviorGR-01	One senior dining alone	Apply statutory benefits to eligible personal consumption.
GR-02	One senior and three regular customers	Identify the senior's eligible consumption.
GR-03	Two seniors at one table	Calculate each senior's eligible benefit.
GR-04	One PWD and three regular customers	Identify the PWD's eligible consumption.
GR-05	Senior and PWD at the same table	Calculate their respective eligible benefits.
GR-06	Shared food	Support legally applicable allocation rules.
GR-07	Individual orders	Use item-level attribution where available.
GR-08	Shared payment	Preserve individual discount calculations when combining payment.
GR-09	Separate payment	Support individual invoices and appropriate discounts.
GR-10	Chair-level QR	Associate orders with diners without assuming the chair occupant's eligibility.

For shared orders without individually identifiable consumption, BIR guidance provides a method for allocating the senior citizen's eligible portion.

7. Online Ordering Rules
#	Rule	DescriptionON-01	Online eligibility	Senior/PWD benefits must be available for eligible online purchases.
ON-02	ID collection	Collect the required identification information.
ON-03	ID validation	Support verification of statutory eligibility.
ON-04	Digital senior ID	Recognize valid digital National Senior Citizen IDs.
ON-05	Discount calculation	Apply the appropriate statutory calculation.
ON-06	Promotional comparison	Offer the more favorable applicable discount.
ON-07	Online invoice	Include required identification and tax information.
ON-08	Digital signature	Do not require a handwritten signature solely for a qualifying online transaction.
ON-09	Data protection	Securely handle submitted identification information.
ON-10	Failed verification	Provide a review process rather than silently denying eligibility.

Sources:

8. QuickDish Implementation Rules

I recommend these additional product requirements.

#	Rule	DescriptionQD-01	Discount engine	Centralize promotion and statutory discount calculations.
QD-02	Discount priority	Evaluate all applicable alternatives.
QD-03	Customer selection	Allow eligible customers to select their preferred lawful discount.
QD-04	Best price recommendation	Highlight the lowest compliant payable amount.
QD-05	Discount transparency	Show the original amount, savings, and final payable amount.
QD-06	Item attribution	Associate eligible items with the appropriate diner.
QD-07	Merchant configuration	Allow merchants to configure voluntary promotion conditions.
QD-08	Legal protection	Prevent merchant settings from overriding mandatory benefits.
QD-09	Discount audit	Record which discount was applied and why.
QD-10	Refund handling	Recalculate affected discounts and taxes when an order is modified or refunded.
QD-11	Promotion versioning	Preserve the promotional terms used at checkout.
QD-12	Discount reporting	Provide merchants with separate promotional and statutory discount reports.
9. Recommended Discount Priority for QuickDish

Rather than applying discounts sequentially, use this decision process:

Identify the customer's statutory eligibility.
Identify eligible food and beverages.
Determine applicable merchant promotions.
Calculate each permitted promotional outcome.
Calculate the statutory discount and VAT exemption.
Compare the final payable amounts.
Present the available lawful options.
Apply the customer's selected option, recommending the most favorable.
Save the calculation breakdown for invoicing and auditing.
Important implementation considerations

Before finalizing the engine, also validate:

Dine-in versus takeout and delivery treatment.
Shared meals, buffet packages, and promotional bundles.
Service charges and delivery fees.
VAT-registered versus non-VAT-registered merchants.
Refunds, partial cancellations, and modified orders.
Acceptable ID verification methods.
BIR-compliant invoices and records.

These areas need more detailed rules than a simple percentage-based discount engine.

Official regulatory references
Republic Act No. 9994: Senior Citizen benefits.
Republic Act No. 10754: PWD benefits.
BIR RMC No. 71-2022: Online purchases, promotions, and discount selection.
BIR RR No. 8-2023: Online invoice requirements.

My recommendation: For QuickDish, treat the statutory rules as non-negotiable constraints and merchant promotions as configurable rules. Keep the discount engine independent from the UI so the same calculations work for chair-level QR orders, shared tables, and future ordering channels.

This is a comprehensive starting checklist for discounts and promotions, not an exhaustive list of every Philippine restaurant regulation. The proposed QuickDish rules should be validated against current BIR and consumer-protection requirements before production.