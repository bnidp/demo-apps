-- The trace that the order came with, so that sending it is part of the same one.
ALTER TABLE orders ADD COLUMN traceparent text;
