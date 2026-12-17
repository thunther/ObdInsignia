# Notas de la caja CANbus (pantalla TopWay · Opel Insignia A 2.0 CDTI 2010)

Lo que se ha visto en los registros CAN («Registro CAN» de la app). Hay que contrastarlo con más coches y pantallas.
Formato del registro: `0x0501  tipo longitud bytes…` (en el código: `arg1 arg2` y después `b[0]…`).

## Mensaje 0x501 (GM) — por tipo

| Tipo | Ejemplo | Bytes | Estado |
|---|---|---|---|
| `31 08` | `31 08 60 90 09 00 00 04 03 F7` | b0 = indicadores (ver abajo) · b1 = tensión ×10 (0x90 = 14,4 V) · b2 = temp. exterior °C (con signo) · b3 bit7 = intermitente izq., bit6 = intermitente der. · b5-b7 = cuentakilómetros (0x0403F7 = 263.159 km) | ✔ comprobado (km correctos) |
| `31 08` b0 | `10` / `20` / `30` / `50` / `60` | bit6 (0x40) **se activa al arrancar el motor** (la tensión sube de 12,5 a 14,5 V a la vez) → hipótesis: motor en marcha. bit5 (0x20) y bit4 (0x10): sin identificar (¿contacto / ACC?) | ⚠ hipótesis, falta confirmar |
| `32 05` | `32 05 03 52 00 00 0D` | b0-b1 = RPM (0x0352 = 850) · b2-b3 = siempre 00 00 · b4 = 13-16 al ralentí y 0 al acelerar o retener → hipótesis: inyección / consumo instantáneo | ✔ RPM · ⚠ b4 hipótesis |
| `04 01` | `04 01 90` / `04 01 10` | bit7 (0x80) = luces encendidas | ✔ comprobado |
| `22 04` / `23 04` | `22 04 00 00 00 00` | solo llegan con la marcha atrás metida (sensores de aparcamiento tras./del.; ceros = sin obstáculo) | ✔ marcha atrás |
| `07 01`, `05 02`, `06 02`, `0A 03` | `07 01 01`, `05 02 A3 09`, `06 02 50 90`, `0A 03 58 00 04` | llegan en ráfaga al dar el contacto o cuando cambia algo (resumen de estado) | ❓ sin identificar |

## Otros mensajes

| Id | Ejemplo | Significado | Estado |
|---|---|---|---|
| `0x050C` | `00 08 05 B5 FF FF…` | b0-b1 = tensión de la batería ×100 (0x05B5 = 14,61 V; 0x04C6 = 12,22 V), cada ~10 s | ✔ comprobado |
| `0x0506` | `00 00 8A 10 78 1E` | solo con la marcha atrás: probablemente ángulo del volante para las líneas de la cámara | ⚠ hipótesis |
| `0x0505` | `00 00 00` / `00 00 20` | puertas | ✔ (ya en la app) |
| `0x0508` | `00 00 00 08` / `10` / `11` / `09` | ¿iluminación / clima? Cambió una vez cerca de «clima auto» | ❓ |

## Lo que la caja NO transmite (probado con marcas ON/OFF)

- **Velocidad** (probado a 0, 30 y 40 km/h): se lee por OBD (PID 010D).
- **4 intermitentes** y **luces de aparcamiento** izq./der.
- **Climatizador**: A/C, AUTO, OFF, ventilador, recirculación, desempañado.
- **Modos de conducción** Sport / Tour y **ESP**.

Pendiente de probar con los botones rápidos: antiniebla, largas, ventanillas, maletero/capó, freno de mano, cinturón, temperaturas del bizona…

## Módulos GMLAN del coche (diagnóstico)

Bus principal (HS-CAN 500 kbit/s), petición 0x24x → respuesta 0x64x (y códigos por 0x54x):
`241` BCM carrocería (dir. 40) · `242` (dir. 31) · `243` EBCM frenos ABS/ESP (dir. 28) · `249` (dir. 72) · `24E` (dir. 38) · `254` (dir. 2B) · motor `7E0` (dir. 11, códigos por `5E8`).

Bus de confort (MS-CAN 95 kbit/s, adaptador STN con `STP63`):
`247` airbag SDM (dir. 58) · `24C` cuadro de instrumentos (dir. 60) · `251` climatizador (dir. 99) · `259` ayuda al aparcamiento (dir. BB) · `25F` «Module 73» (dir. 73).

Códigos GM: servicio `$A9 81 12` (el motor responde primero `7F A9 78` = espera). Borrado: `$04`.
VIN de este coche: código de modelo `GS5EM` (Insignia A), motor `A20DTH`.
