# OBD Insignia

App Android (Kotlin) para leer datos del motor del Opel Insignia 2.0 CDTI (2010) con un adaptador OBD2 vLinker / ELM327 por Bluetooth clásico.

## Compilar
1. Descomprime la carpeta y ábrela en Android Studio (File → Open).
2. Deja que sincronice Gradle (descarga lo necesario la primera vez).
3. Build → Build App Bundle(s) / APK(s) → Build APK(s).
4. El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.

## Uso
- Empareja antes el vLinker en Ajustes → Bluetooth (PIN habitual: 1234).
- Contacto puesto (o motor arrancado) y pulsa **Conectar**. La app recuerda el adaptador y se reconecta sola al abrirla.
- Datos estándar: refrigerante, RPM, carga, aire de admisión, presión del turbo (MAP − atmosférica, en bar) y voltaje.

## PIDs personalizados (FAP, etc.)
- **+ PID**: nombre, cabecera de la ECU (motor: `7E0`), comando (`22` + identificador) y fórmula con los bytes A, B, C… de la respuesta, por ejemplo `(A*256+B)/100`.
- Mantén pulsada una casilla azul para borrarla.
- **Consola**: envía comandos a mano para probar PIDs (por ejemplo `ATSH7E0` y luego `22XXXX`). Las lecturas se pausan mientras está abierta.
- En la casilla: `N/D` = la ECU no devuelve ese dato, `T/O` = sin respuesta, `ERR` = la fórmula pide más bytes de los que llegan.

Solo Bluetooth clásico (SPP). Los vLinker solo BLE no están soportados.

## Créditos de datos
- PIDs de la centralita Opel/GM (presión y temperatura de aceite, vida del aceite, FAP, regeneraciones, turbo): [OBDb](https://github.com/OBDb), licencia CC BY-SA 4.0, tal como los recoge [OpenOBD](https://github.com/Garcy99/OpenOBD) (licencia MIT).
- Descripciones en español de los códigos de avería y su gravedad: [OpenOBD](https://github.com/Garcy99/OpenOBD) (licencia MIT).
- Detalle de licencias en `THIRD_PARTY_NOTICES.md`.

## Dos versiones
- **github**: la que compila GitHub Actions y se actualiza sola desde Releases.
  En el PC: *Build Variants* → `githubDebug`.
- **play**: para Google Play, sin autoactualizador. Versión = fecha y hora de compilación.
  En el PC: *Build → Generate Signed App Bundle* → variante `playRelease` → tu clave de Google.
  La clave (`.jks`) nunca se sube a GitHub.
