<?php
// Copia este fichero como config.php y cambia la contraseña. config.php NO se sube a GitHub.

// Clave que manda la app (la misma que LOG_UPLOAD_KEY en MainActivity.kt). Solo filtra envíos ajenos.
const UPLOAD_KEY = 'ca4daf463de133562d583556e4a0d795';

// Contraseña para ver los registros en ver.php — CÁMBIALA
const VIEW_PASSWORD = 'pon-aqui-tu-contraseña';

// Carpeta donde se guardan (mejor fuera de public_html si tu hosting lo permite)
const REG_DIR = __DIR__ . '/registros';

const MAX_BYTES = 1048576;   // 1 MB por registro
const MAX_PER_HOUR = 10;     // envíos por hora desde la misma conexión
const MAX_FILES = 500;       // se borran los más antiguos al pasar de aquí
