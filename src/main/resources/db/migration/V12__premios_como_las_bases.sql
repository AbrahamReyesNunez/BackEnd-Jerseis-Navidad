-- =====================================================================
-- V12: los premios, como en las bases (apartado 5): 4 en total.
--   POPULAR (voto popular), NAVIDENO, ORIGINAL («El más creativo u original») y EXTRAVAGANTE (jurado).
-- Se quita DIVERTIDO, que no está en las bases. Si hubiera un ganador marcado en DIVERTIDO se borra
-- (al hacer este cambio el jurado todavía no había decidido nada).
-- La restricción se busca por su definición, no por su nombre (ver V11).
-- =====================================================================

DELETE FROM ganadores_categoria WHERE categoria = 'DIVERTIDO';

DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'ganadores_categoria'::regclass AND contype = 'c'
               AND pg_get_constraintdef(oid) LIKE '%categoria%'
    LOOP
        EXECUTE format('ALTER TABLE ganadores_categoria DROP CONSTRAINT %I', r.conname);
    END LOOP;
END $$;

ALTER TABLE ganadores_categoria ADD CONSTRAINT ganadores_categoria_categoria_check
    CHECK (categoria IN ('POPULAR', 'NAVIDENO', 'ORIGINAL', 'EXTRAVAGANTE'));
