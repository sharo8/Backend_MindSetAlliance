-- V23 — Call center agence (espace de travail à part, comme Colis na Nga) et rôles créés par
-- l'administration, rattachés à une branche de MA Workspace (26/12/2026).
--
-- Branches : NULL = Mindset Alliance (toute l'entreprise), CNN = Colis na Nga,
-- CCA = Call center agence, MDR = Mindset du Royaume.

-- 1. Espace « Call center agence » dans le sélecteur de l'en-tête.
INSERT IGNORE INTO projects (code, nom, description, statut, date_lancement, devise_gestion, backend_url) VALUES
    ('CCA', 'Call center agence', 'Call center du support Colis na Nga : appels, rappels, journal et supervision', 'ACTIF', '2026-12-26', 'USD', NULL);

-- 2. Rôles : libellé, description, branche, rôle système (fourni) ou créé par l'administration.
ALTER TABLE roles
    ADD COLUMN libelle VARCHAR(120) NULL,
    ADD COLUMN description VARCHAR(500) NULL,
    ADD COLUMN branche VARCHAR(20) NULL,
    ADD COLUMN systeme TINYINT(1) NOT NULL DEFAULT 1;

-- 3. Permissions du call center (une par tâche ; actions VIEW / CREATE / UPDATE / DELETE).
INSERT IGNORE INTO permissions (code) VALUES
    ('VIEW_CALLCENTER'),
    ('ANSWER_CALLS'),
    ('MANAGE_CALL_LOG'),
    ('SUPERVISE_CALLS'),
    ('MANAGE_CALLCENTER_SETTINGS');

UPDATE permissions SET module = 'Call center', libelle = 'Tableau de bord du call center', decomposable = 0 WHERE code = 'VIEW_CALLCENTER';
UPDATE permissions SET module = 'Call center', libelle = 'Répondre aux appels (poste agent)', decomposable = 0 WHERE code = 'ANSWER_CALLS';
UPDATE permissions SET module = 'Call center', libelle = 'Journal des appels, motifs, notes et rappels', decomposable = 1 WHERE code = 'MANAGE_CALL_LOG';
UPDATE permissions SET module = 'Call center', libelle = 'Supervision : agents, statistiques, réécoute', decomposable = 0 WHERE code = 'SUPERVISE_CALLS';
UPDATE permissions SET module = 'Call center', libelle = 'Réglages : horaires et conservation des enregistrements', decomposable = 1 WHERE code = 'MANAGE_CALLCENTER_SETTINGS';

INSERT IGNORE INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
WHERE r.nom IN ('ADMIN_SYSTEME', 'DIRECTION') AND p.module = 'Call center';

-- 4. Deux rôles de départ pour le call center (modifiables par l'administration).
INSERT IGNORE INTO roles (nom, libelle, description, branche, systeme) VALUES
    ('AGENT_CALL_CENTER', 'Agent du call center', 'Répond aux appels, qualifie chaque appel et fait les rappels.', 'CCA', 0),
    ('SUPERVISEUR_CALL_CENTER', 'Superviseur du call center', 'Suit les agents et les statistiques, réécoute les appels et règle les horaires.', 'CCA', 0);

INSERT IGNORE INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
WHERE r.nom = 'AGENT_CALL_CENTER' AND p.code IN ('VIEW_CALLCENTER', 'ANSWER_CALLS', 'MANAGE_CALL_LOG');

INSERT IGNORE INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
WHERE r.nom = 'SUPERVISEUR_CALL_CENTER' AND p.module = 'Call center';
