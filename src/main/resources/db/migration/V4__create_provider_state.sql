CREATE TABLE provider_state (
    provider text PRIMARY KEY,
    rate_limited_until timestamptz,
    unavailable_until timestamptz,
    blocked boolean NOT NULL DEFAULT false
);
