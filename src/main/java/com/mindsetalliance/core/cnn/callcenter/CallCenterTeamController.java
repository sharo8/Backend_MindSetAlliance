package com.mindsetalliance.core.cnn.callcenter;

import com.mindsetalliance.core.common.security.JwtRoles;
import com.mindsetalliance.core.iam.Agent;
import com.mindsetalliance.core.iam.AgentDirectoryService;
import com.mindsetalliance.core.iam.AgentRole;
import com.mindsetalliance.core.iam.AgentRoleRepository;
import com.mindsetalliance.core.iam.Departement;
import com.mindsetalliance.core.iam.DepartementRepository;
import com.mindsetalliance.core.iam.EffectivePermissionService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Équipe du call center (MA Workspace) : comptes MA qui ont un rôle de la branche « Call center
 * agence », et création d'un nouvel agent (compte MA + rôle d'agent ou de superviseur).
 * Réservé à la supervision (tâche SUPERVISE_CALLS).
 */
@RestController
@RequestMapping("/api/callcenter/team")
public class CallCenterTeamController {

    private static final String PROJECT = CallCenterRelayController.PROJECT;
    private static final Set<String> TEAM_ROLES = Set.of("AGENT_CALL_CENTER", "SUPERVISEUR_CALL_CENTER");

    public record CreateBody(String nom, String prenom, String emailPro, String telephone, Long departementId, String role) {}

    private final AgentRoleRepository agentRoles;
    private final DepartementRepository departements;
    private final AgentDirectoryService directory;
    private final EffectivePermissionService permissions;

    public CallCenterTeamController(AgentRoleRepository agentRoles, DepartementRepository departements,
                                    AgentDirectoryService directory, EffectivePermissionService permissions) {
        this.agentRoles = agentRoles;
        this.departements = departements;
        this.directory = directory;
        this.permissions = permissions;
    }

    @GetMapping
    public List<Map<String, Object>> team() {
        requireSupervisor();
        Map<Long, Map<String, Object>> out = new LinkedHashMap<>();
        for (AgentRole ar : agentRoles.findAllWithGraph()) {
            if (ar.getRole() == null || ar.getAgent() == null) continue;
            boolean cca = PROJECT.equals(ar.getRole().getBranche())
                    || (ar.getProject() != null && PROJECT.equals(ar.getProject().getCode()))
                    || TEAM_ROLES.contains(ar.getRole().getNom());
            if (!cca) continue;
            Agent a = ar.getAgent();
            Map<String, Object> row = out.computeIfAbsent(a.getId(), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", a.getId());
                m.put("nom", a.getNom());
                m.put("prenom", a.getPrenom());
                m.put("email", a.getEmailPro());
                m.put("telephone", a.getTelephone());
                m.put("statut", a.getStatut());
                m.put("roles", new ArrayList<Map<String, Object>>());
                return m;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> roles = (List<Map<String, Object>>) row.get("roles");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("role", ar.getRole().getNom());
            r.put("libelle", ar.getRole().getLibelle() == null ? ar.getRole().getNom() : ar.getRole().getLibelle());
            roles.add(r);
        }
        return new ArrayList<>(out.values());
    }

    @GetMapping("/departements")
    public List<Map<String, Object>> departements() {
        requireSupervisor();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Departement d : departements.findAll()) {
            if ("INACTIF".equals(d.getStatut())) continue;
            out.add(Map.of("id", d.getId(), "nom", d.getNom()));
        }
        return out;
    }

    /** Nouvel agent : compte MA Workspace (mot de passe temporaire / e-mail de bienvenue) + rôle du call center. */
    @PostMapping
    public Map<String, Object> create(@RequestBody CreateBody body) {
        requireSupervisor();
        String role = body.role() != null && TEAM_ROLES.contains(body.role()) ? body.role() : "AGENT_CALL_CENTER";
        return directory.create(new AgentDirectoryService.CreateRequest(body.nom(), body.prenom(), body.emailPro(),
                body.telephone(), body.departementId(), List.of(new AgentDirectoryService.RoleAssign(role, PROJECT)), null));
    }

    private void requireSupervisor() {
        Jwt jwt = JwtRoles.currentJwt();
        Long agentId = JwtRoles.agentId();
        boolean ok = agentId != null && JwtRoles.canSeeProject(PROJECT) && !permissions.isDenied(agentId, "SUPERVISE_CALLS", PROJECT)
                && (JwtRoles.hasFullAccess(jwt) || permissions.hasPermission(agentId, "SUPERVISE_CALLS", PROJECT));
        if (!ok) throw new AccessDeniedException("Réservé à la supervision du call center");
    }
}
