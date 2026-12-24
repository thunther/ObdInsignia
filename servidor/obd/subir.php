<?php
// Recibe los registros CAN que envía nando_OBD2 (botón «Enviar al desarrollador»).
require __DIR__ . '/config.php';
header('Content-Type: text/plain; charset=utf-8');

// Algunos hostings cambian el texto de los errores 500 por su página genérica «Internal Server Error».
// Por eso los fallos del servidor se devuelven con código 200 y el texto «ERROR: …», que la app sí puede leer.
function fin(int $code, string $msg) {
    if ($code >= 500) { http_response_code(200); exit("ERROR: $msg"); }
    http_response_code($code);
    exit($msg);
}

// Cualquier fallo de PHP se devuelve como texto para verlo en la app
set_exception_handler(function ($e) { fin(500, 'Fallo PHP: ' . $e->getMessage() . ' (línea ' . $e->getLine() . ')'); });
set_error_handler(function ($no, $str, $file, $line) { echo "Aviso PHP: $str (línea $line)\n"; return true; });
register_shutdown_function(function () {
    $e = error_get_last();
    if ($e && in_array($e['type'], [E_ERROR, E_PARSE, E_CORE_ERROR, E_COMPILE_ERROR])) {
        if (!headers_sent()) http_response_code(200);
        echo 'ERROR: Fallo PHP: ' . $e['message'] . ' (línea ' . $e['line'] . ')';
    }
});

// Diagnóstico: subir.php?diag=CLAVE muestra si la carpeta de registros se puede escribir
if (isset($_GET['diag']) && hash_equals(UPLOAD_KEY, (string)$_GET['diag'])) {
    $d = REG_DIR;
    echo "PHP " . PHP_VERSION . "\n";
    echo "Carpeta: $d\n";
    echo "Existe: " . (is_dir($d) ? 'sí' : 'no') . "\n";
    if (!is_dir($d)) echo "Se puede crear: " . (@mkdir($d, 0755, true) ? 'sí (creada)' : 'NO') . "\n";
    echo "Se puede escribir: " . (is_writable($d) ? 'sí' : 'NO') . "\n";
    $t = @file_put_contents("$d/.prueba", 'ok');
    echo "Prueba de escritura: " . ($t ? 'OK' : 'FALLA') . "\n";
    @unlink("$d/.prueba");
    $e = error_get_last(); if ($e) echo "Último error: " . $e['message'] . "\n";
    // subir.php?diag=CLAVE&telegram=1 muestra el número de chat de Telegram (escribe antes algo a tu bot)
    if (isset($_GET['telegram'])) {
        if (!defined('TELEGRAM_BOT_TOKEN') || TELEGRAM_BOT_TOKEN === '') exit("\nTelegram: falta TELEGRAM_BOT_TOKEN en config.php\n");
        $r = @file_get_contents('https://api.telegram.org/bot' . TELEGRAM_BOT_TOKEN . '/getUpdates',
            false, stream_context_create(['http' => ['timeout' => 8, 'ignore_errors' => true]]));
        $j = json_decode((string)$r, true);
        if (!($j['ok'] ?? false)) exit("\nTelegram: el token no vale (" . ($j['description'] ?? 'sin respuesta') . ")\n");
        $ids = [];
        foreach ($j['result'] ?? [] as $u) {
            $c = $u['message']['chat'] ?? null;
            if ($c) $ids[$c['id']] = trim(($c['first_name'] ?? '') . ' ' . ($c['username'] ?? ''));
        }
        if (!$ids) exit("\nTelegram: el bot funciona, pero aún no tiene mensajes. Escríbele «hola» en Telegram y recarga.\n");
        echo "\nPon en config.php:\n";
        foreach ($ids as $id => $quien) echo "const TELEGRAM_CHAT_ID = '$id';   // $quien\n";
        exit;
    }
    if (!isset($_GET['simular'])) exit;
    // subir.php?diag=CLAVE&simular=1 hace un envío de prueba completo sin la app
    echo "\nSimulando envío…\n";
    $simulado = "REGISTRO DE PRUEBA desde el navegador\n========== prueba ON ==========\n";
    $_SERVER['HTTP_X_NOTE'] = 'prueba navegador';
}
elseif ($_SERVER['REQUEST_METHOD'] !== 'POST') fin(405, 'nando_OBD2: solo POST');
else {
    // La app manda un formulario normal (como un navegador) para que el firewall del hosting no lo bloquee:
    // campos k (clave), i (instalación), v (versión), m (modelo), n (nota) y r (registro gzip en base64)
    foreach (['k' => 'HTTP_X_KEY', 'i' => 'HTTP_X_INSTALL', 'v' => 'HTTP_X_VERSION', 'm' => 'HTTP_X_MODEL', 'n' => 'HTTP_X_NOTE'] as $campo => $cab)
        if (isset($_POST[$campo])) $_SERVER[$cab] = $_POST[$campo];
    if (!hash_equals(UPLOAD_KEY, (string)($_SERVER['HTTP_X_KEY'] ?? ''))) fin(403, 'Clave incorrecta');
    if (isset($_POST['r'])) {
        $simulado = @gzdecode((string)base64_decode(strtr($_POST['r'], '-_', '+/')));
        if ($simulado === false || $simulado === '') fin(400, 'Registro dañado');
    }
}

$body = $simulado ?? file_get_contents('php://input');
// La app manda el registro comprimido (gzip) para que el cortafuegos del hosting no lo bloquee
if (!isset($simulado) && ($_SERVER['HTTP_X_GZIP'] ?? '') === '1' && $body !== false && $body !== '') {
    $body = @gzdecode($body);
    if ($body === false) fin(400, 'Registro comprimido dañado');
}
if ($body !== false && strlen($body) > MAX_BYTES) fin(413, 'Registro demasiado grande');
if ($body === false || $body === '') fin(400, 'Registro vacío');

if (!is_dir(REG_DIR) && !@mkdir(REG_DIR, 0755, true)) fin(500, 'No se puede crear la carpeta registros');

// Límite de envíos por conexión (la IP no se guarda, solo un resumen irreversible)
$ip = substr(hash('sha256', ($_SERVER['REMOTE_ADDR'] ?? '') . UPLOAD_KEY), 0, 8);
$recientes = 0;
foreach (glob(REG_DIR . "/*_$ip.txt") ?: [] as $f) if (filemtime($f) > time() - 3600) $recientes++;
if ($recientes >= MAX_PER_HOUR) fin(429, 'Demasiados envíos, prueba en una hora');

// Admite letras con tilde y ñ (las notas vienen en español)
$limpio = fn($v, $n) => mb_substr(preg_replace('/[^\p{L}\p{N}._\-+−·,() ]/u', '', (string)$v), 0, $n);
$inst = $limpio($_SERVER['HTTP_X_INSTALL'] ?? 'anon', 16) ?: 'anon';
$ver = $limpio($_SERVER['HTTP_X_VERSION'] ?? '', 20);
$modelo = $limpio($_SERVER['HTTP_X_MODEL'] ?? '', 60);
$nota = $limpio($_SERVER['HTTP_X_NOTE'] ?? '', 300);

$nombre = date('Ymd-His') . '_' . str_replace(' ', '', $inst) . '_' . bin2hex(random_bytes(3)) . "_$ip.txt";
$cabecera = "Recibido: " . date('Y-m-d H:i:s') . "\nInstalación: $inst\nVersión app: $ver\nPantalla: $modelo\nNota: $nota\n\n";
if (@file_put_contents(REG_DIR . "/$nombre", $cabecera . $body) === false) {
    $e = error_get_last();
    fin(500, 'No se pudo guardar el registro' . ($e ? ': ' . $e['message'] : ''));
}

// Aviso de registro nuevo: correo y/o notificación al móvil (ntfy)
$aviso = "Nuevo registro de nando_OBD2\nNota: $nota\nPantalla: $modelo\nVersión: $ver\nInstalación: $inst\n" .
    "Tamaño: " . round(strlen($body) / 1024) . " KB\n\nVer: https://" . ($_SERVER['HTTP_HOST'] ?? 'www.carballino.tv') .
    dirname($_SERVER['SCRIPT_NAME']) . "/ver.php";
$diag = isset($simulado) && isset($_GET['diag']);
if (defined('NOTIFY_EMAIL') && NOTIFY_EMAIL !== '') {
    $from = defined('NOTIFY_FROM') ? NOTIFY_FROM : 'obd@' . ($_SERVER['HTTP_HOST'] ?? 'localhost');
    $ok = @mail(NOTIFY_EMAIL, "=?UTF-8?B?" . base64_encode("nando_OBD2: registro nuevo ($nota)") . "?=", $aviso,
        "From: nando_OBD2 <$from>\r\nContent-Type: text/plain; charset=utf-8", "-f$from");
    if ($diag) echo "Correo: " . ($ok ? "entregado al servidor de correo (si no llega, mira el spam)" : "FALLA mail()") . "\n";
} elseif ($diag) echo "Correo: no configurado (NOTIFY_EMAIL vacío)\n";
if (defined('NTFY_TOPIC') && NTFY_TOPIC !== '') {
    // En un hosting compartido muchas webs salen por la misma IP y ntfy.sh corta por IP
    // («429 Too Many Requests»). Con un token de una cuenta gratuita de ntfy.sh el límite es por usuario.
    $cab = "Title: nando_OBD2: registro nuevo\r\nTags: car\r\nContent-Type: text/plain; charset=utf-8";
    if (defined('NTFY_TOKEN') && NTFY_TOKEN !== '') $cab .= "\r\nAuthorization: Bearer " . NTFY_TOKEN;
    $ctx = stream_context_create(['http' => ['method' => 'POST', 'timeout' => 5, 'ignore_errors' => true,
        'header' => $cab, 'content' => $aviso]]);
    @file_get_contents('https://ntfy.sh/' . rawurlencode(NTFY_TOPIC), false, $ctx);
    $estado = $http_response_header[0] ?? 'sin respuesta';
    if ($diag) echo "ntfy: $estado" . (str_contains($estado, '429') ? " → pon NTFY_TOKEN en config.php" : '') . "\n";
} elseif ($diag) echo "ntfy: no configurado (NTFY_TOPIC vacío)\n";
// Aviso por Telegram: no tiene el límite por IP compartida de ntfy.sh
if (defined('TELEGRAM_BOT_TOKEN') && TELEGRAM_BOT_TOKEN !== '' && defined('TELEGRAM_CHAT_ID') && TELEGRAM_CHAT_ID !== '') {
    $r = @file_get_contents('https://api.telegram.org/bot' . TELEGRAM_BOT_TOKEN . '/sendMessage', false,
        stream_context_create(['http' => ['method' => 'POST', 'timeout' => 5, 'ignore_errors' => true,
            'header' => "Content-Type: application/x-www-form-urlencoded",
            'content' => http_build_query(['chat_id' => TELEGRAM_CHAT_ID, 'text' => "🚗 $aviso",
                'disable_web_page_preview' => 'true'])]]));
    $j = json_decode((string)$r, true);
    if ($diag) echo "Telegram: " . (($j['ok'] ?? false) ? "enviado ✔" : "FALLA (" . ($j['description'] ?? 'sin respuesta') . ")") . "\n";
} elseif ($diag) echo "Telegram: no configurado (TELEGRAM_BOT_TOKEN / TELEGRAM_CHAT_ID vacíos)\n";

// Mantener como mucho MAX_FILES registros
$todos = glob(REG_DIR . '/*.txt') ?: [];
if (count($todos) > MAX_FILES) {
    usort($todos, fn($a, $b) => filemtime($a) <=> filemtime($b));
    foreach (array_slice($todos, 0, count($todos) - MAX_FILES) as $f) @unlink($f);
}
echo "OK";
