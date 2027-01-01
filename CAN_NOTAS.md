# Notas de la caja CANbus (pantalla TopWay · Opel Insignia A 2.0 CDTI 2010)

Lo que se ha visto en los registros CAN («Registro CAN» de la app). Hay que contrastarlo con más coches y pantallas.
Formato del registro: `0x0501  tipo longitud bytes…` (en el código: `arg1 arg2` y después `b[0]…`).

## Mensaje 0x501 (GM) — por tipo

| Tipo | Ejemplo | Bytes | Estado |
|---|---|---|---|
| `31 08` | `31 08 60 90 09 00 00 04 03 F7` | b0 = indicadores (ver abajo) · b1 = tensión ×10 (0x90 = 14,4 V) · b2 = temp. exterior °C (con signo) · b3 bit7 = intermitente izq., bit6 = intermitente der. · b5-b7 = cuentakilómetros (0x0403F7 = 263.159 km) | ✔ comprobado (km e intermitentes reconfirmados 17-12) |
| `31 08` b0 | `10` / `20` / `30` / `50` / `60` | bit6 (0x40) se activa al arrancar el motor **y también al subir/bajar la ventanilla del conductor con el motor parado** (17-12-2026, 15 s) → no es «motor en marcha»; quizá «consumo alto / modo de alimentación RUN». bit5 (0x20) con el contacto puesto (¿ACC/contacto?), bit4 (0x10) sin identificar | ⚠ sin confirmar |
| `32 05` | `32 05 03 52 00 00 0D` | b0-b1 = RPM (0x0352 = 850) · b2-b3 = siempre 00 00 (tampoco circulando: no es la velocidad) · b4 = 13-16 al ralentí, 0 al retener, **y con el motor parado subió 0→17→0 en 1 s** justo al quitar el freno de mano (para quitarlo hay que pisar el freno) → hipótesis: **presión / posición del pedal de freno** (al ralentí parado se suele tener el pie en el freno; al retener, no). Prueba pendiente: motor parado, pisar el freno poco a poco y soltar | ✔ RPM · ⚠ b4 hipótesis |
| `04 01` | `04 01 90` / `04 01 10` | bit7 (0x80) = luces de **posición** encendidas (cambia ~3 s después de encenderlas). Cortas, largas, ráfaga y antiniebla no cambian nada | ✔ comprobado |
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
- (17-12-2026, botones rápidos) **Cortas, ráfaga, antiniebla delantera y trasera, luz interior, cierre centralizado, freno de mano, cinturón, ventilador, temperaturas izq./der. del bizona, desempañado, luneta térmica**: ningún cambio. Solo baja la tensión por el consumo.

Pendiente de probar: largas, puertas una a una, maletero/capó, ventanillas traseras, marcha atrás con obstáculo cerca.

## Módulos GMLAN del coche (diagnóstico)

Bus principal (HS-CAN 500 kbit/s), petición 0x24x → respuesta 0x64x (y códigos por 0x54x):
`241` BCM carrocería (dir. 40) · `242` (dir. 31) · `243` EBCM frenos ABS/ESP (dir. 28) · `249` (dir. 72) · `24E` (dir. 38) · `254` (dir. 2B) · motor `7E0` (dir. 11, códigos por `5E8`).

Bus de confort (MS-CAN 95 kbit/s, adaptador STN con `STP63`):
`247` airbag SDM (dir. 58) · `24C` cuadro de instrumentos (dir. 60) · `251` climatizador (dir. 99) · `259` ayuda al aparcamiento (dir. BB) · `25F` «Module 73» (dir. 73).

Códigos GM: servicio `$A9 81 12` (el motor responde primero `7F A9 78` = espera). Borrado: `$04`.
VIN de este coche: código de modelo `GS5EM` (Insignia A), motor `A20DTH`.

## Textos en la pantalla del cuadro (DIC) · vLinker MC (registro de OPL Monitor, 22/12/2026)
En MS-CAN con identificadores de 29 bits (`STP 64`). Comandos `VT…` propios del vLinker.
1. `VTSET_FM 10B26060,1FFFFF00` · `VT SDST 1A` · `VT SET_CAN_FC 30 00 00, 1, 10B24080` · `STCFCPA 10B24080, 10B26060`
2. `VT SET_HD 10AC0080` → `00 01 02 00 00 00 00` (aviso al cuadro, sin ISO-TP: `ATCAF0`)
3. `ATCAF1` · `VT SET_HD 10B24080` → `02 01 02 02 00` + texto ASCII con líneas separadas por `0D 0A` (ISO-TP). El cuadro contesta desde `10B26060` (dir. 60).
4. Al empezar y al terminar: `VT SET_HD 10400080` → `04 0C 02 FF FF` = **pitido del cuadro** (confirmado en el coche). OPL pita al empezar, hacia el 25 % y al terminar.
5. Vuelta al motor: `STPC` · `STP 33` · `STPO` · `VTSET_FM 7E8,5FF` · `VT SET_CAN_FC 30 00 00, 1, 7E0` · `STCFCPA 7E0, 7E8`.
El texto se repite cada ~2 s (el cuadro lo borra solo).

Progreso de la regeneración: `223274` = A×100/255 % (OPL lo lee en el DPID `$FE` = 3274 + 3275). Sube de 0 a 100 % en ~7 min; `223275` (saturación) bajó de 80 % a 35 %.

Versión genérica para chips STN con MS-CAN (OBDLink MX+/EX…), **sin probar**: `STPC` · `STP 64` · `STPBR 95238` · `STPO` · `STFAC` · `STFAP 10B26060,1FFFFF00` · `STCFCPC` · `STCFCPA 10B24080,10B26060`, y los mismos mensajes con `AT SH`. Vuelta: `STPC` · `STFAC` · `STCFCPC` · `ATCAF1` · `ATSP6`. En la app solo se activa cuando el usuario confirma con «Probar ahora» que ve el texto (evento `cuadro_dic` → `stn_funciona` / `stn_no_se_ve`).

Coches donde se ha visto el texto en el cuadro con vLinker MC: **Insignia A 2010 (A20DTH)** y **Astra J 2010** (27/12/2026, `W0LPE6EF5A…`). Límite comprobado: 59 bytes de texto. Ancho de línea: el propio coche escribe «Control autom. d.» (17 caracteres, letra proporcional); usamos 16 como máximo.

Prueba de longitud (27/12/2026, Insignia): 47 bytes de texto se ven, **60 bytes sale en blanco**, 67 en blanco. **Confirmado: el cuadro admite 64 bytes en total** (5 de cabecera `02 01 02 02 00` + **59 de texto**); 59 se ve. 16 caracteres por línea («bytes: si lo ves») caben con margen, y los dos puntos se ven bien.

## Módulos del Insignia A (OPL Monitor + vLinker, 30/12/2026)
| Bus | Id petición → respuesta | Módulo |
|---|---|---|
| HS | 7E0 → 7E8 | Motor |
| HS | 241 → 641 | Carrocería (BCM) |
| HS | 242 → 642 | Dirección asistida |
| HS | 243 → 643 | Frenos ABS/ESP |
| HS | 249 → 649 | Faros (luces adaptativas) |
| HS | 254 → 654 | Freno de estacionamiento eléctrico |
| MS | 247 → 647 | Airbag |
| MS | 24C → 64C | Cuadro de instrumentos |
| MS | 251 → 651 | Climatizador |
| MS | 259 → 659 | Ayuda al aparcamiento |
| MS | 25F → 65F | «Module 73» en OPL (sin identificar) |

Lectura: `1A90` (VIN), `1A97`, `1ACB`/`1ACC`/`1AC1` (números de pieza y software), `1A9A`, `1A99` (fecha de programación) y averías `03A98112` (respuesta por `5xx`). En MS-CAN, OPL usa `ST P 63` + `VT SWGP GR1, BZF1` (y `GR0` al volver).

## BYD Atto 3 (eléctrico, 2023) — Car Scanner, 01/01/2027

VIN `LGXCE4CB2P…` (WMI `LGX` = BYD). CAN 11 bit 500k (protocolo 6). Modo 01 casi vacío: `0100` → `00 08 00 00` (solo el 0D, velocidad), y una segunda centralita (`7EB`) contesta `7F 01 22` a todo. No hay RPM, refrigerante, etc. por OBD estándar.

Datos propios: `22` + DID, valores **little-endian** (byte bajo primero).

| Centralita | DID | Dato | Fórmula |
|---|---|---|---|
| BMS `7E7 → 7EF` | 220005 | SoC batería | A % |
| | 220008 | Tensión total | (B·256+A) V |
| | 220009 | Corriente | ((B·256+A) − 5000) / 10 A |
| | 22000A / 22000E | Potencia máx. carga / descarga | (B·256+A) / 10 kW |
| | 22000B | Nº de cargas | B·256+A |
| | 220004 | Veces sin potencia completa | B·256+A |
| | 22000F / 220010 | Ah acumulados carga / descarga | C·65536+B·256+A |
| | 220011 / 220012 | kWh acumulados carga / descarga | B·256+A |
| | 22002A…220032 | Celda mín./máx. (nº A+1, tensión (B·256+A) mV, temp. A−40 °C), temp. media | |
| | 22016C…2201BB | Lo mismo por módulo (10 módulos × 8 DID) | |
| | 221FFC | SoC nominal y capacidad actual | (B·256+A)/100 % · (D·256+C)/100 Ah |
| | 221FFE | SoC y capacidad de fábrica | ídem (152 Ah) → SOH = actual / fábrica |
| | 222000 | Tensiones de celdas (multitrama) | |
| PDC `7E2 → 7EA` | 220019 | Temp. agua | A − 40 °C |
| | 220204 / 220205 | Temp. toma de carga DC 1/2 | A − 40 °C |
| | 22021B | Tensión 12 V | (B·256+A) / 10 V |
| EPS `783 → 78B` | 220003 | Ángulo del volante | (A·256+B) / 10 ° |
