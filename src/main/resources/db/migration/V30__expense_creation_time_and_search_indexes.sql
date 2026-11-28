-- Legacy expenses retain NULL: their actual creation instant is not recoverable.
-- New rows receive the real database insertion time; no historical time is fabricated.
ALTER TABLE expenses ADD COLUMN created_at TIMESTAMPTZ;
ALTER TABLE expenses ALTER COLUMN created_at SET DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX expenses_created_cursor_idx ON expenses(created_at DESC NULLS LAST, id DESC);
CREATE INDEX expenses_category_date_idx ON expenses(category_id, occurred_on DESC, id DESC);
