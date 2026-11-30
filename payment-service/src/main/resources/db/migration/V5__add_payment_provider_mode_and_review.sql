ALTER TABLE payment_orders ADD COLUMN provider_mode VARCHAR(16);
ALTER TABLE payment_orders ADD COLUMN needs_manual_review BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE payment_orders ADD COLUMN review_note VARCHAR(255);

-- Backfill pre-existing PayPal orders with SANDBOX mode without modifying their status or re-emitting events.
UPDATE payment_orders
SET provider_mode = 'SANDBOX'
WHERE UPPER(provider) = 'PAYPAL' AND provider_mode IS NULL;
