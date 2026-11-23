# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Stack

- Customer PWA: Next.js, React, TypeScript
- Staff console: Next.js, React, TypeScript
- Backend: Spring Boot
- Database: PostgreSQL
- Payments: PayMongo

## Users

The primary user for the customer surface is a diner seated at a restaurant table in the Philippines. They scan the table QR code on their phone, choose food, pay online, and follow the order without installing an app.

Restaurant administrators manage menus, tables, QR codes, orders, and payment status. Kitchen staff receive paid orders and move them through preparation states.

## Product Purpose

QuickDish is a multi-tenant restaurant ordering SaaS for the Philippines. It reduces waitstaff ordering and payment trips while letting diners order and pay immediately from their own phones.

Success means a diner can complete scan → menu → cart → payment → status quickly, and a paid order reaches the correct restaurant and kitchen without tenant leakage or manual transcription.

## Positioning

QuickDish combines table-specific QR entry, no-install mobile ordering, direct-to-restaurant Philippine payment methods, and a live kitchen workflow. Each restaurant receives funds through its own PayMongo account; QuickDish never holds diner funds.

## Operating Context

- Diners use the customer PWA on mobile phones at restaurant tables, often one-handed and under mixed indoor lighting.
- The table is resolved from an opaque QR token rather than a readable table number.
- Several diners may order independently from the same table.
- Every payment creates one independent order; there is no running table tab in V1.
- Kitchen staff use a live shared board during service.
- Restaurant administrators use a staff console.

## Capabilities and Constraints

- Menu categories, product photos, descriptions, prices, availability, and lightweight priced modifiers.
- Quantity controls, notes, cart, and checkout.
- GCash, Maya, cards, and QR Ph through PayMongo.
- Paid orders only reach the kitchen after authoritative webhook confirmation.
- PHP currency and English UI in V1.
- Menu prices are displayed as final VAT-inclusive prices. QuickDish does not issue BIR receipts in V1.
- V1 supports one branch per restaurant.
- Customer ordering is anonymous; staff authenticate with email and password.
- Shared-schema multi-tenancy with strict restaurant scoping.
- The Longting WeChat Mini Program is a behavior reference only. QuickDish does not depend on WeChat or APIFM.

## Brand Commitments

The product name is QuickDish. No final logo, palette, typography, or other visual identity has been approved.

## Evidence on Hand

- Product design: `docs/superpowers/specs/2026-11-22-quickdish-design.md`
- Source idea: `idea.md`
- Open-source behavior reference: `C:\code_area\Playground\longting-restaurant-order-mini-app`
- Early concept sheet: `mockups/quickdish-screens.html`
- No approved logo, photography library, customer testimonials, usage metrics, or commercial claims exist yet. Future work must not fabricate them.

## Product Principles

- The diner should understand what to do within seconds of scanning.
- Show the table and total clearly at every consequential step.
- Payment truth comes from the backend, never from browser optimism.
- Optimize customer actions for touch, speed, and low cognitive effort.
- Keep restaurant data and payment credentials isolated by tenant.

## Accessibility & Inclusion

Customer and staff web surfaces should meet WCAG 2.2 AA, support keyboard access where applicable, preserve visible focus, provide adequate contrast, and use touch targets suitable for one-handed mobile use.
