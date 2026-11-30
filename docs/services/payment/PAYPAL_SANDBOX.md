# PayPal Sandbox (Demo Checkout)

PayPal Sandbox lets users complete the full `BLUE_TICK` checkout flow in USD (demo project) and **grants/extends Blue Tick** via the existing `payment_event_log` + `payment_outbox` (`payment.completed`) pipeline. MoMo and VNPay are unchanged, and PayPal Live remains disabled by default (`PAYPAL_LIVE_ENABLED=false`).

## Setup

1. In [PayPal Developer Dashboard](https://developer.paypal.com/dashboard/), open **Apps & Credentials → Sandbox** and copy the Sandbox app **Client ID** and **Client Secret**. Under **Sandbox Accounts**, use a Personal Sandbox buyer account during checkout.
2. Set in `Snapgram-Server/.env` (never commit secrets):

   ```dotenv
   PAYPAL_SANDBOX_ENABLED=true
   PAYPAL_CLIENT_ID=<Sandbox Client ID>
   PAYPAL_CLIENT_SECRET=<Sandbox Client Secret>
   PAYPAL_BLUE_TICK_USD_CENTS=799
   # Optional: Webhook ID created under the Sandbox app for POST /api/payments/paypal/webhook
   PAYPAL_SANDBOX_WEBHOOK_ID=
   FRONTEND_URL=https://app.maintaindev.id.vn
   ```

   - Existing historical orders in the database remain untouched (migration `V5` sets `provider_mode='SANDBOX'` without modifying statuses or re-emitting events).
   - If you also register a Sandbox webhook (`PAYMENT.CAPTURE.COMPLETED`, `PAYMENT.CAPTURE.REFUNDED`, `PAYMENT.CAPTURE.REVERSED`) pointing to `https://api.maintaindev.id.vn/api/payments/paypal/webhook` and set `PAYPAL_SANDBOX_WEBHOOK_ID`, the backend verifies signatures against `https://api-m.sandbox.paypal.com` and processes Sandbox orders strictly isolated from Live.
