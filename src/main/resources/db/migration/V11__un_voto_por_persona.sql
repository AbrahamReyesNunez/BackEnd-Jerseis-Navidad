-- =====================================================================
-- V11: un voto por persona (antes 3-2-1, ver V2) y empate en el voto popular.
--
-- 1. Cada voto vale 1 punto. Se cambió antes de que empezara la votación: si ya hubiera
--    votos de 2 o 3 puntos, esta migración FALLA a propósito (no se pueden convertir sin
--    decidir qué hacer con ellos).
-- 2. Si hay empate en el primer puesto del voto popular, lo decide el jurado (en persona) y
--    el admin lo marca en la web: se guarda como una fila más de ganadores_categoria con
--    categoria = 'POPULAR'. Ver RankingService.ganadorPopular y JuradoService.elegir.
--
-- Las restricciones se buscan por su definición y no por su nombre, porque en la BD de
-- Supabase las tablas se crearon a mano y los nombres pueden ser otros.
-- =====================================================================

DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'votos'::regclass AND contype = 'c'
               AND pg_get_constraintdef(oid) LIKE '%puntos%'
    LOOP
        EXECUTE format('ALTER TABLE votos DROP CONSTRAINT %I', r.conname);
    END LOOP;

    FOR r IN SELECT conname FROM pg_constraint
             WHERE conrelid = 'ganadores_categoria'::regclass AND contype = 'c'
               AND pg_get_constraintdef(oid) LIKE '%categoria%'
    LOOP
        EXECUTE format('ALTER TABLE ganadores_categoria DROP CONSTRAINT %I', r.conname);
    END LOOP;
END $$;

ALTER TABLE votos ADD CONSTRAINT votos_puntos_check CHECK (puntos = 1);

ALTER TABLE ganadores_categoria ADD CONSTRAINT ganadores_categoria_categoria_check
    CHECK (categoria IN ('POPULAR', 'DIVERTIDO', 'ORIGINAL', 'NAVIDENO', 'EXTRAVAGANTE'));
