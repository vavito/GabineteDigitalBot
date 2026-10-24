CREATE TABLE google_oauth_states (
    state_hash VARCHAR(64) PRIMARY KEY,
    verifier_encrypted TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ
);

CREATE INDEX google_oauth_states_expiry_idx ON google_oauth_states (expires_at);

CREATE TABLE google_oauth_connection (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    subject VARCHAR(255) NOT NULL UNIQUE,
    email VARCHAR(320) NOT NULL,
    access_token_encrypted TEXT,
    refresh_token_encrypted TEXT,
    access_token_expires_at TIMESTAMPTZ,
    granted_scopes TEXT NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('CONNECTED', 'DISCONNECTED')),
    connected_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);
