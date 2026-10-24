package br.com.gabinetedigital.integration.google;

import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Encrypts Google access and refresh tokens before they are persisted. */
@Component
public class GoogleTokenCipher {
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GoogleOAuthProperties properties;

    public GoogleTokenCipher(GoogleOAuthProperties properties) {
        this.properties = properties;
    }

    public String encrypt(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Token Google vazio.");
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, nonce));
            byte[] ciphertext = cipher.doFinal(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(nonce) + "." + Base64.getEncoder().encodeToString(ciphertext);
        } catch (Exception failure) {
            throw new IllegalStateException("Não foi possível proteger credencial Google.");
        }
    }

    public String decrypt(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Credencial Google ausente.");
        try {
            String[] pieces = value.split("\\.", 2);
            if (pieces.length != 2) throw new IllegalArgumentException("Credencial Google inválida.");
            byte[] nonce = Base64.getDecoder().decode(pieces[0]);
            byte[] ciphertext = Base64.getDecoder().decode(pieces[1]);
            if (nonce.length != NONCE_BYTES) throw new IllegalArgumentException("Credencial Google inválida.");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, nonce));
            return new String(cipher.doFinal(ciphertext), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception failure) {
            throw new IllegalStateException("Não foi possível abrir credencial Google; confira a chave de criptografia configurada.");
        }
    }

    private SecretKeySpec key() {
        try {
            byte[] bytes = Base64.getDecoder().decode(properties.encryptionKeyBase64());
            if (bytes.length != 32) throw new IllegalArgumentException("A chave precisa ter 32 bytes.");
            return new SecretKeySpec(bytes, "AES");
        } catch (RuntimeException failure) {
            throw new IllegalStateException("GOOGLE_OAUTH_ENCRYPTION_KEY deve ser Base64 de uma chave de 32 bytes.");
        }
    }
}
