<?php
// Recibe los registros CAN que envía nando_OBD2 (botón «Enviar al desarrollador»).
require __DIR__ . '/config.php';
header('Content-Type: text/plain; charset=utf-8');

function fin(int $code, string $msg) { http_response_code($code); exit($msg); }

if ($_SERVER['REQUEST_METHOD'] !== 'POST') fin(405, 'nando_OBD2: solo POST');
if (!hash_equals(UPLOAD_KEY, $_SERVER['HTTP_X_KEY'] ?? '')) fin(403, 'Clave incorrecta');

$body = file_get_contents('php://input', false, null, 0, MAX_BYTES + 1);
if ($body === false || $body === '') fin(400, 'Registro vacío');
if (strlen($body) > MAX_BYTES) fin(413, 'Registro demasiado grande');

if (!is_dir(REG_DIR) && !mkdir(REG_DIR, 0750, true)) fin(500, 'No se puede crear la carpeta');

// Límite de envíos por conexión (la IP no se guarda, solo un resumen irreversible)
$ip = substr(hash('sha256', ($_SERVER['REMOTE_ADDR'] ?? '') . UPLOAD_KEY), 0, 8);
$recientes = 0;
foreach (glob(REG_DIR . "/*_$ip.txt") ?: [] as $f) if (filemtime($f) > time() - 3600) $recientes++;
if ($recientes >= MAX_PER_HOUR) fin(429, 'Demasiados envíos, prueba en una hora');

$limpio = fn($v, $n) => substr(preg_replace('/[^A-Za-z0-9._\- ]/', '', (string)$v), 0, $n);
$inst = $limpio($_SERVER['HTTP_X_INSTALL'] ?? 'anon', 16) ?: 'anon';
$ver = $limpio($_SERVER['HTTP_X_VERSION'] ?? '', 20);
$modelo = $limpio($_SERVER['HTTP_X_MODEL'] ?? '', 60);
$nota = $limpio($_SERVER['HTTP_X_NOTE'] ?? '', 80);

$nombre = date('Ymd-His') . '_' . str_replace(' ', '', $inst) . '_' . bin2hex(random_bytes(3)) . "_$ip.txt";
$cabecera = "Recibido: " . date('Y-m-d H:i:s') . "\nInstalación: $inst\nVersión app: $ver\nPantalla: $modelo\nNota: $nota\n\n";
if (file_put_contents(REG_DIR . "/$nombre", $cabecera . $body, LOCK_EX) === false) fin(500, 'No se pudo guardar');

// Mantener como mucho MAX_FILES registros
$todos = glob(REG_DIR . '/*.txt') ?: [];
if (count($todos) > MAX_FILES) {
    usort($todos, fn($a, $b) => filemtime($a) <=> filemtime($b));
    foreach (array_slice($todos, 0, count($todos) - MAX_FILES) as $f) @unlink($f);
}
echo "OK";
