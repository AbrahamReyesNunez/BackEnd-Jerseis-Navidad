-- =====================================================================
-- V10: «Continuar con Google» (registrarse e iniciar sesión con una cuenta de Google).
--
-- google_sub es el id de la cuenta de Google (el campo "sub" de su ID token). Se guarda
-- el "sub" y no el email porque el email de una cuenta de Google puede cambiar y el "sub" no.
-- NULL = la cuenta no está enlazada con Google. UNIQUE: una cuenta de Google, una del concurso.
--
-- password_hash sigue siendo NOT NULL: quien se registra con Google recibe el hash de una
-- contraseña aleatoria que nadie conoce (si quiere una, la pone con «¿Has olvidado tu contraseña?»).
-- =====================================================================

ALTER TABLE usuarios ADD COLUMN google_sub VARCHAR(255) UNIQUE;
