# PayPal Live Checkout & Webhook

PayPal Live lets users pay for `BLUE_TICK` in **fixed USD** via PayPal Orders v2 and grants/extends the Blue Tick through the existing `payment.completed` outbox flow (same entitlement pipeline as MoMo and VNPay). PayPal Live is **disabled by default** and is strictly isolated from PayPal Sandbox.

## 1. PayPal Developer Dashboard Setup (Live — NOT Sandbox, NOT IPN)

1. Open [PayPal Developer Dashboard](https://developer.paypal.com/dashboard/) → **Apps & Credentials → Live** → select Snapgram's Live app.
2. Copy the Live **Client ID** and **Client Secret** (do not reuse Sandbox credentials).
3. Under **Webhooks** of that **same Live app**, register:
   - **Webhook URL:** `https://api.maintaindev.id.vn/api/payments/paypal/webhook`
   - **Events:**
     - `PAYMENT.CAPTURE.COMPLETED`
     - `PAYMENT.CAPTURE.REFUNDED`
     - `PAYMENT.CAPTURE.REVERSED`
4. Copy the generated **Webhook ID** from the Live app. (Classic IPN is not used.)

## 2. Backend Environment Variables (`Snapgram-Server/.env`)

Set these on the server running `payment-service` (never commit secrets or pass them to frontend Docker builds):

```dotenv
PAYPAL_LIVE_ENABLED=true
PAYPAL_LIVE_CLIENT_ID=<Live Client ID>
PAYPAL_LIVE_CLIENT_SECRET=<Live Client Secret>
PAYPAL_LIVE_WEBHOOK_ID=<Live Webhook ID>
# Fixed USD price in cents corresponding to 199,000 VND (e.g. 799 = $7.99 USD).
# Required (> 0); there is intentionally no $1 default for Live.
PAYPAL_LIVE_BLUE_TICK_USD_CENTS=<agreed_usd_cents>
# Optional: enforce PayPal payee.merchant_id match
PAYPAL_LIVE_MERCHANT_ID=
# Must be an HTTPS origin (no path)
FRONTEND_URL=https://app.maintaindev.id.vn
```

When `PAYPAL_LIVE_ENABLED=true` and all required fields are valid, checkout prioritizes **PayPal Live**. Sandbox orders (`provider_mode='SANDBOX'`) stay isolated on Sandbox endpoints (`api-m.sandbox.paypal.com`) and are ignored by Live webhooks. For demo environments where `PAYPAL_LIVE_ENABLED=false` and `PAYPAL_SANDBOX_ENABLED=true`, completed Sandbox orders also enqueue `payment.completed` so Blue Tick activation works end-to-end.

## 3. Rollout Order

1. Deploy `api-gateway` (opens **POST only** on `/api/payments/paypal/webhook`; options/create/capture remain JWT-protected).
2. Deploy `payment-service` (Flyway runs `V5__add_payment_provider_mode_and_review.sql`, backfilling all existing PayPal orders to `SANDBOX`).
3. Deploy `Snapgram_client` and `snapgram-admin`.

## 4. Refunds & Reversals

- Verified **full refund** or **reversal** webhooks mark the order `REFUNDED` and set `needsManualReview=true` so admins manually review/adjust Blue Tick (avoiding incorrect auto-revocation when users have stacked extensions). Delayed `PAYMENT.CAPTURE.COMPLETED` events on a `REFUNDED` order are ignored and never re-grant Blue Tick.
- Verified **partial refund** webhooks keep the order `SUCCESS` and set `needsManualReview=true` with a reconciliation note in Admin.
