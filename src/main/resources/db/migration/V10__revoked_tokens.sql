-- Logout revokes the access token (by jti) until it would have expired anyway; expired rows are purged on the next logout.
CREATE TABLE sporthub.revoked_tokens (
    jti        varchar(64) PRIMARY KEY,
    expires_at timestamptz NOT NULL
);
CREATE INDEX ix_revoked_tokens_expires_at ON sporthub.revoked_tokens (expires_at);
