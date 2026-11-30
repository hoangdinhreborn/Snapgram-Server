ALTER TABLE payment_orders ADD COLUMN provider_order_id VARCHAR(64);

CREATE UNIQUE INDEX uq_payment_orders_provider_order_id
    ON payment_orders(provider, provider_order_id)
    WHERE provider_order_id IS NOT NULL;
