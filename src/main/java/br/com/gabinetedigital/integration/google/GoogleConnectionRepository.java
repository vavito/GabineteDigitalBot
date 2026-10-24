package br.com.gabinetedigital.integration.google;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class GoogleConnectionRepository {
    public record StoredConnection(String subject, String email, String accessTokenEncrypted,
                                   String refreshTokenEncrypted, Instant expiresAt, String scopes,
                                   Instant connectedAt, boolean connected) {}

    private final JdbcTemplate jdbc;

    public GoogleConnectionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<StoredConnection> find() {
        return jdbc.query("SELECT subject, email, access_token_encrypted, refresh_token_encrypted, "
                + "access_token_expires_at, granted_scopes, connected_at, status "
                + "FROM google_oauth_connection WHERE id = 1",
            (rs, row) -> new StoredConnection(rs.getString("subject"), rs.getString("email"),
                rs.getString("access_token_encrypted"), rs.getString("refresh_token_encrypted"),
                rs.getTimestamp("access_token_expires_at") == null ? null : rs.getTimestamp("access_token_expires_at").toInstant(),
                rs.getString("granted_scopes"), rs.getTimestamp("connected_at").toInstant(),
                "CONNECTED".equals(rs.getString("status")))).stream().findFirst();
    }

    @Transactional
    public void save(String subject, String email, String accessTokenEncrypted, String refreshTokenEncrypted,
                     Instant expiresAt, String scopes, Instant connectedAt) {
        int updated = update(subject, email, accessTokenEncrypted, refreshTokenEncrypted, expiresAt, scopes, connectedAt);
        if (updated == 0) {
            try {
                jdbc.update("INSERT INTO google_oauth_connection (id, subject, email, access_token_encrypted, "
                        + "refresh_token_encrypted, access_token_expires_at, granted_scopes, status, connected_at, updated_at) "
                        + "VALUES (1, ?, ?, ?, ?, ?, ?, 'CONNECTED', ?, ?)",
                    subject, email, accessTokenEncrypted, refreshTokenEncrypted, Timestamp.from(expiresAt), scopes,
                    Timestamp.from(connectedAt), Timestamp.from(connectedAt));
            } catch (DuplicateKeyException concurrentConnection) {
                update(subject, email, accessTokenEncrypted, refreshTokenEncrypted, expiresAt, scopes, connectedAt);
            }
        }
    }

    @Transactional
    public void updateAccessToken(String accessTokenEncrypted, String refreshTokenEncrypted,
                                  Instant expiresAt, Instant now) {
        jdbc.update("UPDATE google_oauth_connection SET access_token_encrypted = ?, "
                + "refresh_token_encrypted = COALESCE(?, refresh_token_encrypted), access_token_expires_at = ?, "
                + "status = 'CONNECTED', updated_at = ? WHERE id = 1",
            accessTokenEncrypted, refreshTokenEncrypted, Timestamp.from(expiresAt), Timestamp.from(now));
    }

    @Transactional
    public void markDisconnected(Instant now) {
        jdbc.update("UPDATE google_oauth_connection SET access_token_encrypted = NULL, refresh_token_encrypted = NULL, "
            + "status = 'DISCONNECTED', updated_at = ? WHERE id = 1", Timestamp.from(now));
    }

    private int update(String subject, String email, String accessTokenEncrypted, String refreshTokenEncrypted,
                       Instant expiresAt, String scopes, Instant connectedAt) {
        return jdbc.update("UPDATE google_oauth_connection SET subject = ?, email = ?, access_token_encrypted = ?, "
                + "refresh_token_encrypted = ?, access_token_expires_at = ?, granted_scopes = ?, status = 'CONNECTED', "
                + "connected_at = ?, updated_at = ? WHERE id = 1",
            subject, email, accessTokenEncrypted, refreshTokenEncrypted, Timestamp.from(expiresAt), scopes,
            Timestamp.from(connectedAt), Timestamp.from(connectedAt));
    }
}
