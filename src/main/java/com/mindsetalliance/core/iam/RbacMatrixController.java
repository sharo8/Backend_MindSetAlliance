package com.mindsetalliance.core.iam;

import com.mindsetalliance.core.audit.AuditService;
import com.mindsetalliance.core.common.BusinessException;
import com.mindsetalliance.core.common.security.JwtRoles;
import com.mindsetalliance.core.common.security.RequirePermissions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
public class RbacMatrixController {

    private final RoleRepository roleRepository;
    private final PermissionRepository permissionRepository;
    private final AuditService auditService;
    private final RbacMatrixService rbacMatrixService;
    private final ProjectRepository projectRepository;

    public RbacMatrixController(RoleRepository roleRepository, PermissionRepository permissionRepository,
                                AuditService auditService, RbacMatrixService rbacMatrixService,
                                ProjectRepository projectRepository) {
        this.roleRepository = roleRepository;
        this.permissionRepository = permissionRepository;
        this.auditService = auditService;
        this.rbacMatrixService = rbacMatrixService;
        this.projectRepository = projectRepository;
    }

    @RequirePermissions({"MANAGE_PERMISSIONS", "MANAGE_USERS"})
    @GetMapping("/api/roles")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> roles() {
        return roleRepository.findAll().stream().map(this::toRole).toList();
    }

    @RequirePermissions({"MANAGE_PERMISSIONS", "MANAGE_USERS", "MANAGE_ACCESS"})
    @GetMapping("/api/permissions")
    @Transactional(readOnly = true)
    public List<Map<String, Object>> permissions() {
        return permissionRepository.findAll().stream().map(this::toPermission).toList();
    }

    @RequirePermissions({"MANAGE_PERMISSIONS", "MANAGE_USERS", "MANAGE_ACCESS"})
    @GetMapping("/api/roles/{id}/permissions")
    @Transactional(readOnly = true)
    public Map<String, Object> rolePermissions(@PathVariable Long id) {
        Role role = roleRepository.findById(id).orElseThrow(() -> new BusinessException("Rôle introuvable", 404));
        Map<String, Object> body = toRole(role);
        body.put("permissions", permissionRepository.findCodesByRoleId(id));
        return body;
    }

    @RequirePermissions({"MANAGE_PERMISSIONS"})
    @PutMapping("/api/roles/{id}/permissions")
    @Transactional
    public Map<String, Object> replacePermissions(@PathVariable Long id, @RequestBody PermissionUpdate body) {
        Role role = roleRepository.findById(id).orElseThrow(() -> new BusinessException("Rôle introuvable", 404));
        Set<Permission> next = new HashSet<>();
        for (String code : body.permissions() == null ? List.<String>of() : body.permissions()) {
            next.add(permissionRepository.findByCode(code)
                    .orElseThrow(() -> new BusinessException("Permission introuvable : " + code)));
        }
        role.getPermissions().clear();
        role.getPermissions().addAll(next);
        auditService.record(JwtRoles.agentId(), "UPDATE_ROLE_PERMISSIONS", "ROLE", id, null,
                Map.of("count", next.size()));
        Map<String, Object> result = toRole(role);
        result.put("permissions", next.stream().map(Permission::getCode).sorted().toList());
        result.put("message", "Matrice de permissions enregistrée.");
        return result;
    }

    @RequirePermissions({"MANAGE_PERMISSIONS"})
    @PostMapping("/api/roles/permissions-matrix/preview")
    public Map<String, Object> previewMatrix(@RequestBody MatrixUpdate body) {
        return rbacMatrixService.preview(body.roles());
    }

    @RequirePermissions({"MANAGE_PERMISSIONS"})
    @PutMapping("/api/roles/permissions-matrix")
    public Map<String, Object> saveMatrix(@RequestBody MatrixUpdate body) {
        return rbacMatrixService.save(body.roles());
    }

    // ── Rôles créés par l'administration, rattachés à une branche de MA Workspace ──

    /** Nouveau rôle ou modification : nom affiché, description et branche (null = Mindset Alliance). */
    public record RoleBody(String libelle, String description, String branche, List<String> permissions) {}

    @RequirePermissions({"MANAGE_PERMISSIONS"})
    @PostMapping("/api/roles")
    @Transactional
    public Map<String, Object> createRole(@RequestBody RoleBody body) {
        String libelle = required(body.libelle());
        Role role = new Role();
        role.setNom(uniqueCode(libelle));
        role.setLibelle(libelle);
        role.setDescription(trim(body.description(), 500));
        role.setBranche(branche(body.branche()));
        role.setSysteme(false);
        for (String code : body.permissions() == null ? List.<String>of() : body.permissions()) {
            role.getPermissions().add(permissionRepository.findByCode(code)
                    .orElseThrow(() -> new BusinessException("Permission introuvable : " + code)));
        }
        roleRepository.save(role);
        auditService.record(JwtRoles.agentId(), "CREATE_ROLE", "ROLE", role.getId(), null,
                Map.of("nom", role.getNom(), "branche", role.getBranche() == null ? "ENTREPRISE" : role.getBranche()));
        Map<String, Object> result = toRole(role);
        result.put("message", "Rôle créé.");
        return result;
    }

    @RequirePermissions({"MANAGE_PERMISSIONS"})
    @PutMapping("/api/roles/{id}")
    @Transactional
    public Map<String, Object> updateRole(@PathVariable Long id, @RequestBody RoleBody body) {
        Role role = roleRepository.findById(id).orElseThrow(() -> new BusinessException("Rôle introuvable", 404));
        if (body.libelle() != null) role.setLibelle(required(body.libelle()));
        role.setDescription(trim(body.description(), 500));
        if (!role.isSysteme()) {
            String next = branche(body.branche());
            boolean changed = next == null ? role.getBranche() != null : !next.equals(role.getBranche());
            if (changed && rbacMatrixService.agentsCount(role.getId()) > 0) {
                throw new BusinessException("Ce rôle est attribué à des agents : retirez-le d'abord pour changer sa branche.", 409);
            }
            role.setBranche(next);
        }
        auditService.record(JwtRoles.agentId(), "UPDATE_ROLE", "ROLE", id, null, Map.of("nom", role.getNom()));
        Map<String, Object> result = toRole(role);
        result.put("message", "Rôle enregistré.");
        return result;
    }

    @RequirePermissions({"MANAGE_PERMISSIONS"})
    @DeleteMapping("/api/roles/{id}")
    @Transactional
    public Map<String, Object> deleteRole(@PathVariable Long id) {
        Role role = roleRepository.findById(id).orElseThrow(() -> new BusinessException("Rôle introuvable", 404));
        if (role.isSysteme()) throw new BusinessException("Ce rôle est fourni avec MA Workspace : il ne peut pas être supprimé.", 409);
        if (rbacMatrixService.agentsCount(role.getId()) > 0) {
            throw new BusinessException("Ce rôle est encore attribué à des agents : retirez-le d'abord.", 409);
        }
        role.getPermissions().clear();
        roleRepository.delete(role);
        auditService.record(JwtRoles.agentId(), "DELETE_ROLE", "ROLE", id, null, Map.of("nom", role.getNom()));
        return Map.of("message", "Rôle supprimé.");
    }

    private Map<String, Object> toRole(Role role) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", role.getId());
        row.put("nom", role.getNom());
        row.put("libelle", role.getLibelle() != null && !role.getLibelle().isBlank() ? role.getLibelle() : rbacMatrixService.roleLibelle(role.getNom()));
        row.put("description", role.getDescription());
        row.put("branche", role.getBranche());
        row.put("systeme", role.isSysteme());
        row.put("agentsCount", rbacMatrixService.agentsCount(role.getId()));
        return row;
    }

    private String branche(String code) {
        if (code == null || code.isBlank() || "ENTREPRISE".equalsIgnoreCase(code)) return null;
        String c = code.trim().toUpperCase(java.util.Locale.ROOT);
        projectRepository.findByCode(c).orElseThrow(() -> new BusinessException("Branche inconnue : " + c));
        return c;
    }

    /** Code technique unique tiré du nom affiché : « Agent du call center » → AGENT_DU_CALL_CENTER. */
    private String uniqueCode(String libelle) {
        String base = java.text.Normalizer.normalize(libelle, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (base.isEmpty()) base = "ROLE";
        if (base.length() > 44) base = base.substring(0, 44);
        String code = base;
        int i = 2;
        while (roleRepository.findByNom(code).isPresent()) code = base + "_" + i++;
        return code;
    }

    private static String required(String v) {
        String t = trim(v, 120);
        if (t == null) throw new BusinessException("Donnez un nom au rôle.");
        return t;
    }

    private static String trim(String v, int max) {
        if (v == null || v.isBlank()) return null;
        String t = v.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private Map<String, Object> toPermission(Permission permission) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", permission.getId());
        row.put("code", permission.getCode());
        row.put("module", permission.getModule() == null ? "Général" : permission.getModule());
        row.put("libelle", permission.getLibelle() == null || permission.getLibelle().isBlank()
                || permission.getLibelle().equals(permission.getCode())
                ? defaultPermissionLibelle(permission.getCode())
                : permission.getLibelle());
        row.put("decomposable", permission.isDecomposable());
        return row;
    }

    private static String defaultPermissionLibelle(String code) {
        if (code == null) {
            return "";
        }
        return switch (code) {
            case "VIEW_VITRINE" -> "Voir la vitrine consolidée";
            default -> code;
        };
    }

    public record PermissionUpdate(List<String> permissions) {}
    public record MatrixUpdate(List<RbacMatrixService.RolePermissionPatch> roles) {}
}
