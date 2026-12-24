-- V21: sesiones independientes por dispositivo
-- Cada login crea una sesión (session_id) con su access token y su refresh token.
-- Las filas previas solo guardaban access tokens ya vencidos: se eliminan, por lo
-- que los usuarios deben iniciar sesión una vez tras el despliegue.
DELETE FROM tokens;

ALTER TABLE tokens ADD COLUMN session_id VARCHAR(36) NOT NULL;
ALTER TABLE tokens ADD COLUMN expires_at TIMESTAMP   NOT NULL;

CREATE INDEX idx_tokens_session_id ON tokens (session_id);
