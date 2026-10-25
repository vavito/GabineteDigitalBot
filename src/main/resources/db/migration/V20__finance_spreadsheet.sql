CREATE TABLE finance_spreadsheet_config (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    status VARCHAR(20) NOT NULL CHECK (status IN ('NOT_CREATED', 'CREATING', 'CONFIGURING', 'READY', 'UNKNOWN')),
    spreadsheet_id VARCHAR(255),
    spreadsheet_url VARCHAR(1000),
    updated_at TIMESTAMPTZ NOT NULL,
    CHECK ((status IN ('CONFIGURING', 'READY') AND spreadsheet_id IS NOT NULL AND spreadsheet_url IS NOT NULL)
        OR (status IN ('NOT_CREATED', 'CREATING', 'UNKNOWN')
            AND spreadsheet_id IS NULL AND spreadsheet_url IS NULL))
);

INSERT INTO finance_spreadsheet_config (id, status, updated_at)
VALUES (1, 'NOT_CREATED', now());

ALTER TABLE expenses
    ADD COLUMN sheet_synced_at TIMESTAMPTZ,
    ADD COLUMN sheet_tab_name VARCHAR(100);
