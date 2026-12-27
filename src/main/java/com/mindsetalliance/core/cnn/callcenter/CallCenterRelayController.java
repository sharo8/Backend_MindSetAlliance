package com.mindsetalliance.core.cnn.callcenter;

import com.mindsetalliance.core.audit.AuditService;
import com.mindsetalliance.core.cnn.CnnProperties;
import com.mindsetalliance.core.common.security.JwtRoles;
import com.mindsetalliance.core.iam.AgentRepository;
import com.mindsetalliance.core.iam.EffectivePermissionService;
import com.nimbusds.jose.jwk.RSAKey;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Call center agence : relais vers le module call center de Colis na Nga.
 *
 * {@code /api/callcenter/**} → {@code <backend Colis na Nga>/api/admin/callcenter/**}. MA Core
 * vérifie la tâche confiée à l'agent dans la branche « Call center agence » (CCA) puis signe un
 * jeton de 60 s qui transmet son e-mail et son nom : Colis na Nga sait ainsi quel agent répond.
 *
 * Tâches (permissions) : VIEW_CALLCENTER (tableau de bord), ANSWER_CALLS (poste agent),
 * MANAGE_CALL_LOG (journal, motifs, notes, rappels), SUPERVISE_CALLS (agents, statistiques,
 * réécoute des enregistrements), MANAGE_CALLCENTER_SETTINGS (horaires, conservation).
 */
@RestController
@RequestMapping("/api/callcenter")
public class CallCenterRelayController {

    public static final String PROJECT = "CCA";
    private static final Logger log = LoggerFactory.getLogger(CallCenterRelayController.class);
    private static final String PREFIX = "/api/callcenter";
    private static final List<String> TASKS = List.of("VIEW_CALLCENTER", "ANSWER_CALLS", "MANAGE_CALL_LOG",
            "SUPERVISE_CALLS", "MANAGE_CALLCENTER_SETTINGS");

    private final CnnProperties properties;
    private final EffectivePermissionService permissions;
    private final AuditService auditService;
    private final AgentRepository agents;
    private final JwtEncoder jwtEncoder;
    private final RSAKey rsaKey;
    private final String issuer;
    private final RestClient restClient;
    /** Envoi des enregistrements : plusieurs mégaoctets, parfois sur une connexion lente. */
    private final RestClient uploadClient;

    public CallCenterRelayController(CnnProperties properties, EffectivePermissionService permissions, AuditService auditService,
                                     AgentRepository agents, JwtEncoder jwtEncoder, RSAKey rsaKey,
                                     @Value("${ma.auth.issuer}") String issuer) {
        this.properties = properties;
        this.permissions = permissions;
        this.auditService = auditService;
        this.agents = agents;
        this.jwtEncoder = jwtEncoder;
        this.rsaKey = rsaKey;
        this.issuer = issuer;
        Duration timeout = Duration.ofSeconds(Math.max(5, properties.getApi().getTimeoutSeconds()));
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(timeout);
        this.restClient = RestClient.builder().requestFactory(factory).build();
        JdkClientHttpRequestFactory slow = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build());
        slow.setReadTimeout(Duration.ofMinutes(5));
        this.uploadClient = RestClient.builder().requestFactory(slow).build();
    }

    /** Tâches de l'agent dans le call center (menus et boutons de l'interface). */
    @GetMapping("/access")
    public Map<String, Object> access() {
        Jwt jwt = JwtRoles.currentJwt();
        Long agentId = JwtRoles.agentId();
        List<String> granted = new ArrayList<>();
        for (String task : TASKS) if (allowed(jwt, agentId, task)) granted.add(task);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("configured", properties.getApi().configured());
        body.put("tasks", granted);
        return body;
    }

    @RequestMapping("/api/**")
    public ResponseEntity<byte[]> relay(HttpServletRequest request) throws IOException {
        if (!properties.getApi().configured()) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "Colis na Nga n'est pas configuré (MA_CNN_API_BASE_URL).");
        }
        String rawPath = request.getRequestURI().substring(request.getContextPath().length());
        String subPath = rawPath.substring((PREFIX + "/api").length());
        if (subPath.contains("..") || subPath.contains("//")) return error(HttpStatus.BAD_REQUEST, "Chemin invalide.");
        List<String> seg = Arrays.stream(subPath.split("/")).filter(s -> !s.isBlank()).toList();
        String method = request.getMethod().toUpperCase(Locale.ROOT);
        List<String> required = requiredTasks(method, seg);
        if (required.isEmpty()) return error(HttpStatus.NOT_FOUND, "Route du call center non relayée.");

        Jwt jwt = JwtRoles.currentJwt();
        Long agentId = JwtRoles.agentId();
        if (required.stream().noneMatch(task -> allowed(jwt, agentId, task))) {
            throw new AccessDeniedException("Tâche non confiée à cet agent");
        }

        String base = properties.getApi().getBaseUrl().replaceAll("/+$", "");
        String query = request.getQueryString();
        URI target = URI.create(base + "/api/admin/callcenter" + subPath + (query == null || query.isBlank() ? "" : "?" + query));
        byte[] body = request.getInputStream().readAllBytes();
        String contentType = request.getContentType();
        String token = relayToken(jwt, agentId);
        ResponseEntity<byte[]> response;
        try {
            RestClient client = seg.contains("recording") ? uploadClient : restClient;
            RestClient.RequestBodySpec spec = client.method(HttpMethod.valueOf(method)).uri(target).headers(h -> {
                h.set("X-MA-Relay", token);
                h.setAccept(List.of(MediaType.APPLICATION_JSON, MediaType.ALL));
                if (contentType != null && body.length > 0) h.set(HttpHeaders.CONTENT_TYPE, contentType);
            });
            if (body.length > 0) spec = spec.body(body);
            response = spec.exchange((req, res) -> {
                HttpHeaders headers = new HttpHeaders();
                MediaType type = res.getHeaders().getContentType();
                if (type != null) headers.setContentType(type);
                byte[] payload = res.getBody() == null ? new byte[0] : res.getBody().readAllBytes();
                return new ResponseEntity<>(payload, headers, res.getStatusCode());
            });
        } catch (Exception e) {
            log.warn("Call center : Colis na Nga injoignable ({} {}) : {}", method, subPath, e.getMessage());
            return error(HttpStatus.BAD_GATEWAY, "Colis na Nga ne répond pas. Réessayez dans un instant.");
        }
        // Journal d'audit MA pour les actions qui changent quelque chose (hors signe de vie du poste).
        if (!"GET".equals(method) && response.getStatusCode().is2xxSuccessful()) {
            try {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("methode", method);
                details.put("chemin", "/api/admin/callcenter" + subPath);
                String action = seg.isEmpty() ? "ACTION" : seg.get(seg.size() - 1).toUpperCase(Locale.ROOT).replace('-', '_');
                auditService.record(agentId, truncate("CALLCENTER_" + action), "CALLCENTER", null, null, details);
            } catch (Exception e) {
                log.warn("Audit du call center impossible : {}", e.getMessage());
            }
        }
        return response;
    }

    /**
     * Tâches qui ouvrent chaque route (l'une suffit). Une route inconnue n'est jamais relayée.
     */
    static List<String> requiredTasks(String method, List<String> seg) {
        if (seg.isEmpty()) return List.of();
        String first = seg.get(0);
        String last = seg.get(seg.size() - 1);
        return switch (first) {
            case "desk" -> List.of("ANSWER_CALLS");
            case "reasons" -> "GET".equals(method) ? TASKS : List.of();
            case "stats", "analytics" -> "GET".equals(method) ? List.of("VIEW_CALLCENTER", "SUPERVISE_CALLS") : List.of();
            // Équipe : lecture par le tableau de bord, changements (état, langues, ajout) par la supervision.
            case "agents" -> "GET".equals(method) ? List.of("VIEW_CALLCENTER", "SUPERVISE_CALLS") : List.of("SUPERVISE_CALLS");
            case "settings" -> "GET".equals(method) ? TASKS : List.of("MANAGE_CALLCENTER_SETTINGS");
            case "callbacks" -> "GET".equals(method) ? List.of("MANAGE_CALL_LOG", "SUPERVISE_CALLS", "ANSWER_CALLS") : List.of();
            case "calls" -> {
                if (seg.size() == 1) yield "GET".equals(method) ? List.of("MANAGE_CALL_LOG", "SUPERVISE_CALLS") : List.of();
                if (seg.size() == 2) yield "GET".equals(method) ? List.of("MANAGE_CALL_LOG", "SUPERVISE_CALLS", "ANSWER_CALLS") : List.of();
                yield switch (last) {
                    case "accept", "decline", "end", "hold" -> List.of("ANSWER_CALLS");
                    case "assign" -> List.of("SUPERVISE_CALLS");
                    case "qualification", "callback", "callback-done" -> List.of("ANSWER_CALLS", "MANAGE_CALL_LOG");
                    // Enregistrement : envoyé par l'agent qui a pris l'appel, réécouté par la supervision.
                    case "recording" -> "GET".equals(method) ? List.of("SUPERVISE_CALLS") : List.of("ANSWER_CALLS");
                    default -> List.of();
                };
            }
            default -> List.of();
        };
    }

    private boolean allowed(Jwt jwt, Long agentId, String task) {
        if (agentId == null || !JwtRoles.canSeeProject(PROJECT)) return false;
        if (permissions.isDenied(agentId, task, PROJECT)) return false;
        if (JwtRoles.hasFullAccess(jwt)) return true;
        return permissions.hasPermission(agentId, task, PROJECT);
    }

    private String relayToken(Jwt jwt, Long agentId) {
        String name = agentId == null ? null : agents.findById(agentId)
                .map(a -> ((a.getPrenom() == null ? "" : a.getPrenom()) + " " + (a.getNom() == null ? "" : a.getNom())).trim())
                .filter(n -> !n.isBlank()).orElse(null);
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of("colis-na-nga"))
                .subject(jwt.getSubject())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(60))
                .id(UUID.randomUUID().toString())
                .claim("act", String.valueOf(jwt.getClaimAsString("email")))
                .claim("cnnRelay", true);
        if (name != null) claims.claim("actName", name);
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(rsaKey.getKeyID()).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }

    private static String truncate(String value) {
        return value.length() > 50 ? value.substring(0, 50) : value;
    }

    private static ResponseEntity<byte[]> error(HttpStatus status, String message) {
        String json = "{\"status\":" + status.value() + ",\"message\":\"" + message.replace("\"", "'") + "\"}";
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(json.getBytes(StandardCharsets.UTF_8));
    }
}
