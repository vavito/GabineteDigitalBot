package br.com.gabinetedigital.integration.storage;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.attachments.storage")
public record AttachmentStorageProperties(String provider, String baseUrl, String bucket, String apiKey) {
    @AssertTrue(message = "Para usar Supabase Storage, configure SUPABASE_URL, SUPABASE_STORAGE_BUCKET e SUPABASE_SECRET_KEY.")
    public boolean isSupabaseConfigurationValid() {
        if (!"supabase".equalsIgnoreCase(provider)) return true;
        if (baseUrl == null || baseUrl.isBlank() || bucket == null || !bucket.matches("[A-Za-z0-9_-]{1,100}"))
            return false;
        return apiKey != null && !apiKey.isBlank();
    }
}
