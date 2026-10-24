package br.com.gabinetedigital.integration.google;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class GoogleOAuthStateRepository {
    public record StoredState(String verifierEncrypted) {}

    private final JdbcTemplate jdbc;

    public GoogleOAuthStateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void save(String stateHash, String verifierEncrypted, Instant expiresAt, Instant now) {
        jdbc.update("DELETE FROM google_oauth_states WHERE expires_at <= ? OR consumed_at IS NOT NULL",
            Timestamp.from(now));
        jdbc.update("INSERT INTO google_oauth_states (state_hash, verifier_encrypted, created_at, expires_at) VALUES (?, ?, ?, ?)",
            stateHash, verifierEncrypted, Timestamp.from(now), Timestamp.from(expiresAt));
    }

    @Transactional
    public Optional<StoredState> consume(String stateHash, Instant now) {
        int claimed = jdbc.update("UPDATE google_oauth_states SET consumed_at = ? "
                + "WHERE state_hash = ? AND consumed_at IS NULL AND expires_at > ?",
            Timestamp.from(now), stateHash, Timestamp.from(now));
        if (claimed != 1) return Optional.empty();
        StoredState stored = jdbc.queryForObject(
            "SELECT verifier_encrypted FROM google_oauth_states WHERE state_hash = ? AND consumed_at = ?",
            (rs, row) -> new StoredState(rs.getString("verifier_encrypted")), stateHash, Timestamp.from(now));
        jdbc.update("DELETE FROM google_oauth_states WHERE state_hash = ?", stateHash);
        return Optional.ofNullable(stored);
    }
}
