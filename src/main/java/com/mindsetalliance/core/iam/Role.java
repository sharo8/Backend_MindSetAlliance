package com.mindsetalliance.core.iam;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;

import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "roles")
public class Role {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String nom;
    /** Nom affiché (rôles créés par l'administration). */
    private String libelle;
    private String description;
    /** Branche de MA Workspace : null = Mindset Alliance, CNN = Colis na Nga, CCA = Call center agence… */
    private String branche;
    /** Rôle fourni avec MA Workspace (non supprimable) ou créé par l'administration. */
    private boolean systeme = true;

    @ManyToMany
    @JoinTable(name = "role_permissions",
            joinColumns = @JoinColumn(name = "role_id"),
            inverseJoinColumns = @JoinColumn(name = "permission_id"))
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Set<Permission> permissions = new HashSet<>();

    public Long getId() { return id; }
    public String getNom() { return nom; }
    public void setNom(String nom) { this.nom = nom; }
    public Set<Permission> getPermissions() { return permissions; }
    public String getLibelle() { return libelle; }
    public void setLibelle(String libelle) { this.libelle = libelle; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getBranche() { return branche; }
    public void setBranche(String branche) { this.branche = branche; }
    public boolean isSysteme() { return systeme; }
    public void setSysteme(boolean systeme) { this.systeme = systeme; }
}
