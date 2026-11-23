Yes. What you’re describing is a very common restaurant setup in China: a WeChat Mini Program for QR ordering and WeChat Pay.

A customer does not need to install your own app. They scan a QR code in WeChat, your Mini Program opens, they order food, and then pay through WeChat.

Recommended flow
Customer sits at Table 12
        ↓
Scans QR using WeChat
        ↓
WeChat Mini Program opens
        ↓
Table ID = 12 detected automatically
        ↓
Customer browses menu
        ↓
Adds food to cart
        ↓
Place Order
        ↓
WeChat Pay
        ↓
Payment successful
        ↓
Kitchen receives order
        ↓
Staff prepares food


WeChat officially supports QR codes that open a specific Mini Program page, including passing information to that page. That makes a QR-per-table model practical.

For example:

Table 01 → QR → /pages/menu?table=01
Table 02 → QR → /pages/menu?table=02
Table 03 → QR → /pages/menu?table=03

Small MVP I would build

Since you're already comfortable with backend APIs and web development, I wouldn't over-engineer the first version.

Customer Mini Program

Scan QR
Menu
Food details/options
Shopping cart
Confirm order
WeChat Pay
Order status

Restaurant Admin

Orders
Menu management
Categories
Table management
QR-code generation
Payment status

Kitchen view

NEW ORDERS

Table 12
----------------
2 × Beef Noodles
1 × Xiao Long Bao
2 × Coke

Paid: ¥86.00

[ Accept ] [ Preparing ] [ Ready ]

Technology stack

Given your background, I'd recommend:

Part	TechnologyCustomer UI	WeChat Mini Program
Mini Program language	TypeScript
Backend	Spring Boot or Node.js/NestJS
Database	PostgreSQL
Cache/session	Redis, optional initially
Payments	WeChat Pay API v3
Admin UI	React
Kitchen UI	React
Hosting	Tencent Cloud or another WeChat-compatible backend setup

The payment part should go through your backend, rather than having the Mini Program create payment transactions itself. WeChat Pay's current Mini Program flow provides an API where the merchant backend creates the transaction, including the merchant ID, Mini Program AppID, order number, amount/details and HTTPS notification URL.

Simple architecture
              ┌──────────────────┐
QR CODE ────→ │ WeChat Mini App  │
              │                  │
              │ Menu             │
              │ Cart             │
              │ Checkout         │
              └────────┬─────────┘
                       │ REST API
                       ▼
              ┌──────────────────┐
              │ Backend API      │
              │                  │
              │ Menu             │
              │ Orders           │
              │ Tables           │
              │ Payments         │
              └───────┬──────────┘
                      │
          ┌───────────┼──────────────┐
          ▼           ▼              ▼
     PostgreSQL   WeChat Pay    Kitchen/Admin

Database model

For an MVP you only need roughly:

restaurants
  id
  name

tables
  id
  restaurant_id
  table_number
  qr_token

categories
  id
  restaurant_id
  name

products
  id
  category_id
  name
  description
  price
  image
  available

orders
  id
  table_id
  order_number
  status
  payment_status
  total

order_items
  id
  order_id
  product_id
  quantity
  unit_price
  notes

payments
  id
  order_id
  provider
  transaction_id
  amount
  status


One important design choice: don't just put table=12 in production QR codes. Use an opaque token such as:

/pages/menu?scene=H7K92P


Your backend resolves:

H7K92P
   ↓
Restaurant: Shanghai Kitchen
Branch: Nanjing Road
Table: 12


This will be much easier to manage securely, especially if you later turn this into a multi-restaurant SaaS product.

What you need from WeChat

The two important pieces are:

1. WeChat Mini Program

Register the Mini Program and obtain its AppID.

WeChat provides APIs to generate permanent Mini Program Codes that open particular Mini Program pages. For large numbers of codes, WeChat specifically provides a code-generation option intended for high-volume scenarios.

2. WeChat Pay

The restaurant needs the appropriate WeChat Pay merchant setup. Your server then creates the payment transaction and receives the payment notification.

Start small

I would make Version 1 only:

Customer

QR scan
Menu
Categories
Product photo
Add/remove quantity
Cart
Checkout
WeChat Pay
Order confirmation

Restaurant

Login
View incoming orders
Accept order
Preparing
Ready
Completed
Manage menu
Generate table QR

Leave coupons, loyalty points, reservations, delivery, reviews and membership out for now.

That gives you a clean MVP:

Scan → Order → Pay → Kitchen → Serve.

For you, I think the most practical next step is designing the Mini Program screens + backend API endpoints + database schema first, then wiring WeChat Pay after ordering works end-to-end.