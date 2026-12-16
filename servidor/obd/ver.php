<?php
// Lista y muestra los registros recibidos. Protegido con la contraseña de config.php.
require __DIR__ . '/config.php';
session_start();
header('X-Robots-Tag: noindex');

if (isset($_POST['pass'])) {
    if (hash_equals(VIEW_PASSWORD, $_POST['pass'])) { session_regenerate_id(true); $_SESSION['obd'] = true; }
    else { sleep(2); $error = 'Contraseña incorrecta'; }
}
if (isset($_GET['salir'])) { $_SESSION = []; session_destroy(); header('Location: ver.php'); exit; }

if (empty($_SESSION['obd'])) { ?>
<!DOCTYPE html><html lang="es"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Registros nando_OBD2</title>
<body style="font-family:system-ui;max-width:420px;margin:60px auto;padding:0 16px">
<h2>Registros nando_OBD2</h2>
<?php if (!empty($error)) echo "<p style='color:#c00'>$error</p>"; ?>
<form method="post"><input type="password" name="pass" placeholder="Contraseña" autofocus style="width:100%;padding:10px;font-size:16px">
<button style="margin-top:10px;padding:10px 20px">Entrar</button></form></body></html>
<?php exit; }

$valido = fn($n) => preg_match('/^[A-Za-z0-9._\-]+\.txt$/', $n) && is_file(REG_DIR . "/$n");

if (isset($_GET['f']) && $valido($_GET['f'])) {
    header('Content-Type: text/plain; charset=utf-8');
    if (isset($_GET['descargar'])) header('Content-Disposition: attachment; filename="' . $_GET['f'] . '"');
    readfile(REG_DIR . '/' . $_GET['f']);
    exit;
}
if (isset($_POST['borrar']) && $valido($_POST['borrar'])) { unlink(REG_DIR . '/' . $_POST['borrar']); header('Location: ver.php'); exit; }

$files = glob(REG_DIR . '/*.txt') ?: [];
usort($files, fn($a, $b) => filemtime($b) <=> filemtime($a));
?>
<!DOCTYPE html><html lang="es"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Registros nando_OBD2</title>
<body style="font-family:system-ui;max-width:900px;margin:30px auto;padding:0 16px">
<h2>Registros nando_OBD2 (<?= count($files) ?>) <small style="font-weight:normal"><a href="?salir">salir</a></small></h2>
<table style="border-collapse:collapse;width:100%">
<tr style="text-align:left"><th>Fecha</th><th>Instalación</th><th>Nota</th><th>Tamaño</th><th></th></tr>
<?php foreach ($files as $f):
    $n = basename($f);
    $cab = file_get_contents($f, false, null, 0, 400);
    preg_match('/Instalación: (.*)/', $cab, $i); preg_match('/Nota: (.*)/', $cab, $no); ?>
<tr style="border-top:1px solid #ddd">
<td><?= date('d/m/Y H:i', filemtime($f)) ?></td>
<td><?= htmlspecialchars($i[1] ?? '') ?></td>
<td><?= htmlspecialchars($no[1] ?? '') ?></td>
<td><?= round(filesize($f) / 1024) ?> KB</td>
<td><a href="?f=<?= urlencode($n) ?>" target="_blank">ver</a> · <a href="?f=<?= urlencode($n) ?>&descargar">bajar</a>
<form method="post" style="display:inline" onsubmit="return confirm('¿Borrar?')"><input type="hidden" name="borrar" value="<?= htmlspecialchars($n) ?>"><button>borrar</button></form></td>
</tr>
<?php endforeach; ?>
</table></body></html>
