-- =====================================================================
-- V13: sin rol JURADO. El jurado decide en persona y no tiene cuenta: lo que decide lo marca el ADMIN.
-- Quedan dos roles: USUARIO y ADMIN. Si alguna cuenta tenía JURADO, pasa a USUARIO.
-- La restricción se busca por su definición, no por su nombre (ver V11).
-- =====================================================================

UPDATE usuarios SET rol = 'USUARIO' WHERE rol = 'JURADO';

DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'usuarios'::regclass AND contype = 'c'
               AND pg_get_constraintdef(oid) LIKE '%rol%'
    LOOP
        EXECUTE format('ALTER TABLE usuarios DROP CONSTRAINT %I', r.conname);
    END LOOP;
END $$;

ALTER TABLE usuarios ADD CONSTRAINT usuarios_rol_check CHECK (rol IN ('USUARIO', 'ADMIN'));
