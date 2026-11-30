# PayPal Sandbox

PayPal is an optional **test-only** checkout for `BLUE_TICK`. The service always uses the PayPal Sandbox API. A completed sandbox capture appears in payment history, but does not publish `payment.completed` and does not grant or extend the account's verified badge. MoMo and VNPay are unchanged.

## Setup

1. In the [PayPal Developer Dashboard](https://developer.paypal.com/dashboard/), open **Apps & Credentials → Sandbox** and create or select an app associated with a sandbox business account. Under **Sandbox Accounts**, create or choose a separate Personal Sandbox buyer. Use the buyer's sandbox credentials at checkout, not a live PayPal login.
2. On the machine running `payment-service`, set these in the backend `.env` (do not commit the ID/secret or put them in any browser build arguments):

   ```dotenv
   PAYPAL_SANDBOX_ENABLED=true
   PAYPAL_CLIENT_ID=<sandbox app client ID>
   PAYPAL_CLIENT_SECRET=<sandbox app client secret>
   PAYPAL_BLUE_TICK_USD_CENTS=100
   FRONTEND_URL=http://localhost:3000
   ```

   `100` is USD 1.00. `FRONTEND_URL` is the web app's HTTPS origin, or an HTTP loopback origin for local tests. For a hosted environment it must match the origin actually used to sign in. Make sure the web app can call its API gateway and maintain the Snapgram login cookie. The buyer's browser follows the redirect; PayPal does not need to reach a backend webhook in this flow. No webhook registration is required.
3. Apply the backend update first (Flyway adds the PayPal order ID column), then update the web app and, optionally, the admin UI. No DB reset is needed. Leave the feature flag off in environments where you do not want test checkout to appear.

## Smoke test

- Sign in to Snapgram, open `/verified`, select **PayPal Sandbox** and confirm the test price displayed in USD.
- Approve using the Personal Sandbox buyer. The return page should confirm the order, and history/admin should show the USD amount and test marker. Confirm the verified badge/expiry did not change.
- Reload the result page: the capture should not repeat. Cancel a separate checkout: it must not mark the order paid. An unresolved order expires on the existing schedule; admin reconciliation can check an already completed capture but cannot initiate one.
- If the return page cannot reach the API, check the configured frontend and API origins before retrying. In particular, if a production Tunnel is disconnected or a maintenance Worker blocks the site, use a working local or staging environment instead.
