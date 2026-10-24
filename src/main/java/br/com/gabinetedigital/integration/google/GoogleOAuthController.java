package br.com.gabinetedigital.integration.google;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/integrations/google/oauth")
public class GoogleOAuthController {
    private static final String START_PATH = "/api/integrations/google/oauth/start";
    private static final String STATUS_PATH = "/api/integrations/google/oauth/status";
    private static final String DISCONNECT_PATH = "/api/integrations/google/oauth/disconnect";
    private static final String CALLBACK_PATH = "/api/integrations/google/oauth/callback";
    private final GoogleOAuthProperties properties;
    private final GoogleOAuthService oauth;

    public GoogleOAuthController(GoogleOAuthProperties properties, GoogleOAuthService oauth) {
        this.properties = properties;
        this.oauth = oauth;
    }

    @PostMapping("/start")
    public ResponseEntity<?> start(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .cacheControl(CacheControl.noStore()).build();
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(oauth.startAuthorization());
        } catch (GoogleOAuthNotConfiguredException notConfigured) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .body(Map.of("message", "Configure as credenciais OAuth Google no Render antes de iniciar a conexão."));
        }
    }

    @GetMapping("/status")
    public ResponseEntity<?> status(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .cacheControl(CacheControl.noStore()).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(oauth.status());
    }

    @PostMapping("/disconnect")
    public ResponseEntity<?> disconnect(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        if (!authorized(authorization)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .cacheControl(CacheControl.noStore()).build();
        try {
            oauth.disconnect();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("connected", false, "message", "A conexão Google foi encerrada."));
        } catch (GoogleOAuthNotConfiguredException notConfigured) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .body(Map.of("message", "OAuth Google ainda não está configurado."));
        }
    }

    @GetMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> callback(@RequestParam(required = false) String state,
                                           @RequestParam(required = false) String code,
                                           @RequestParam(required = false) String error) {
        HttpHeaders headers = callbackHeaders();
        try {
            oauth.completeAuthorization(state, code, error);
            return new ResponseEntity<>("<!doctype html><html lang=\"pt-BR\"><meta charset=\"utf-8\">"
                + "<title>Conta conectada</title><body><h1>Conta Google conectada</h1>"
                + "<p>Você pode fechar esta página e voltar ao Telegram.</p></body></html>", headers, HttpStatus.OK);
        } catch (RuntimeException failure) {
            return new ResponseEntity<>("<!doctype html><html lang=\"pt-BR\"><meta charset=\"utf-8\">"
                + "<title>Conexão não concluída</title><body><h1>Não foi possível concluir a conexão</h1>"
                + "<p>Volte ao responsável pelo assistente para gerar um novo link de autorização.</p></body></html>",
                headers, HttpStatus.BAD_REQUEST);
        }
    }

    private boolean authorized(String header) {
        String expected = properties.startToken();
        if (expected == null || expected.isBlank() || header == null || !header.startsWith("Bearer ")) return false;
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = header.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }

    private static HttpHeaders callbackHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "html", StandardCharsets.UTF_8));
        headers.setCacheControl(CacheControl.noStore());
        headers.set("Referrer-Policy", "no-referrer");
        headers.set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'");
        headers.set("X-Content-Type-Options", "nosniff");
        return headers;
    }
}
