-- nexxo-fp: f41526d5
-- Shop (e-commerce simulator) schema: one seeded cart, orders paid through the wallet merchant API.

CREATE TABLE products (
  id          int PRIMARY KEY,
  sku         varchar(30)  NOT NULL UNIQUE,
  name        varchar(80)  NOT NULL,
  price_minor bigint       NOT NULL CHECK (price_minor > 0),
  image_url   varchar(300)
);

CREATE TABLE cart_items (
  id         int PRIMARY KEY,
  product_id int NOT NULL REFERENCES products (id),
  quantity   int NOT NULL CHECK (quantity > 0)
);

CREATE TABLE orders (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  order_ref         varchar(64) NOT NULL UNIQUE,
  total_minor       bigint      NOT NULL CHECK (total_minor > 0),
  status            varchar(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PAID', 'EXPIRED')),
  wallet_payment_id uuid,
  created_at        timestamptz NOT NULL DEFAULT now(),
  paid_at           timestamptz
);

INSERT INTO products (id, sku, name, price_minor, image_url) VALUES
  (1, 'HP-100',  'Wireless headphones', 5999, NULL),
  (2, 'USBC-1M', 'USB-C cable 1 m',      950, NULL),
  (3, 'CASE-01', 'Phone case',          1901, NULL);

-- Cart total: 5999 + 2 x 950 + 1901 = 9800 cents ($98.00), below Alice's opening $100.00.
INSERT INTO cart_items (id, product_id, quantity) VALUES
  (1, 1, 1),
  (2, 2, 2),
  (3, 3, 1);
