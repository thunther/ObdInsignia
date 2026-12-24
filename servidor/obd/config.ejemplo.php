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

// Aviso de registro nuevo (deja '' para no usarlo)
const NOTIFY_EMAIL = '';              // tu correo: te llega un email por cada registro
const NOTIFY_FROM = 'obd@carballino.tv'; // remitente (mejor una dirección del propio dominio)
const NTFY_TOPIC = '';                // aviso al móvil con la app ntfy (nombre de tema largo y difícil de adivinar)
// Token de una cuenta gratuita de ntfy.sh (Account → Access tokens, empieza por «tk_»).
// Necesario en hostings compartidos: sin él ntfy.sh corta por IP con «429 Too Many Requests».
const NTFY_TOKEN = '';

// Aviso por Telegram (recomendado en hosting compartido). Crea un bot con @BotFather,
// pega aquí su token, escríbele «hola» y abre subir.php?diag=CLAVE&telegram=1 para ver tu número de chat.
const TELEGRAM_BOT_TOKEN = '';
const TELEGRAM_CHAT_ID = '';
