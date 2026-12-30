CREATE TABLE orders (
    id            bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_id    text        NOT NULL,
    quantity      integer     NOT NULL,
    -- None until shipping has it.
    tracking_code text,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX orders_waiting ON orders (id) WHERE tracking_code IS NULL;
