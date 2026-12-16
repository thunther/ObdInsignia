# nando_OBD2

App Android (Kotlin) para ver en tiempo real los datos del Opel Insignia 2.0 CDTI (2010) con un adaptador OBD2 vLinker / ELM327 por Bluetooth clásico. Pensada también para las pantallas Android chinas con caja CANbus (TopWay).

- Descarga: [última versión en Releases](https://github.com/thunther/ObdInsignia/releases/latest). La app se actualiza sola desde ahí.
- [Política de privacidad](https://thunther.github.io/ObdInsignia/privacidad.html)

## Coches compatibles
Se ha desarrollado y probado en un **Opel Insignia A 2.0 CDTI (2010)**, pero sirve para muchos más:

- **Cualquier coche con OBD2** (gasolina desde 2001 y diésel desde 2004 en Europa): RPM, temperaturas, turbo, batería, códigos de avería del motor y estado para la ITV.
- **Coches del grupo GM de la misma época (2008–2017 aprox.)**, que usan el mismo sistema de diagnóstico (GMLAN):
  - **Opel / Vauxhall**: Insignia A, Astra J, Zafira C (Tourer), Meriva B, Mokka, Cascada, Ampera…
  - **Chevrolet**: Cruze, Orlando, Malibu, Trax, Captiva…
  - **Buick**: Regal (gemelo del Insignia), LaCrosse, Verano, Encore…
  - **Saab 9-5 (2010–2012)**, **Holden** (Australia) y **Cadillac** de la misma plataforma.

  En estos funcionan también los códigos de avería del resto de módulos (ABS, airbag, carrocería, cuadro, climatizador…) y los datos GM del motor.
- **Datos del filtro de partículas (FAP), aceite y regeneraciones**: comprobados en el motor **2.0 CDTI (A20DTH y familia)**. En otros motores diésel de GM muchos coinciden, pero alguno puede no responder (sale «N/D» y se oculta).
- **Pantalla con caja CANbus**: probada con pantallas **TopWay** y caja para Opel/GM. Con otras pantallas o cajas, lo que llega (temperatura exterior, luces, marcha atrás…) puede variar.

¿Tienes otro modelo? Usa la app y, si algo no sale bien, envía el registro desde Más ⋮ → Registro CAN, o abre una incidencia en GitHub.

## Funciones

### Pantallas
Se cambia entre ellas con las pestañas de arriba:
- **Principal**: los datos que elijas de las demás pantallas. Por defecto: saturación del FAP, km desde la regeneración, tensión de la batería, refrigerante, aire de admisión, vida del aceite y presión del turbo.
- **FAP**: saturación, presión diferencial, temperatura de escape, km y duración media de las regeneraciones, km desde el cambio del filtro…
- **Batería**: tensión, estado de carga y corriente (módulo BCM), carga del alternador.
- **Frenos / ABS**: velocidad de cada rueda (en un bloque con forma de coche), ángulo del volante, presión de freno y pedal, con lectura continua.
- **Otros**: embrague, temperatura del aceite y el resto de datos.

### Relojes
Algunas casillas llevan un marco que se va llenando como una aguja y cambia de color:
- **RPM**: escala de 0 a 5000 (diésel). Pasa sola a 7000 si se superan las 5000 y la mantiene un mes. Los límites verde, amarillo y rojo dependen de la temperatura del motor, y el fondo se pone en rojo si te pasas en frío.
- **Refrigerante** (40–120 °C): azul hasta 75, verde hasta 95, naranja de 96 a 100, rojo por encima.
- **Temperatura de escape** (0–700 °C), **saturación del FAP** (0–100 %), **presión diferencial** (0–20 kPa) y **batería** (9–15 V), cada uno con sus umbrales.
- **Saturación del FAP**: cuando sube, una secuencia de luces recorre el marco hacia arriba durante 5 s. Mientras regenera, las luces van en sentido contrario.
- **Ángulo del volante**: la barra sale del centro de arriba hacia el lado del giro. Hasta 90° recorre la franja superior y el resto, hasta 500°, baja por el lateral.
- **Temperatura exterior** (de la caja CANbus): color e icono según la temperatura, aviso sonoro por debajo de 3 °C o por encima de 36 °C, y consejo de conducción suave por encima de 40 °C.

### Avisos
- **Regeneración del FAP**: aviso de inicio y fin, para no parar el motor a mitad.
- **Presión y nivel de aceite**: testigos en pantalla y pitido.
- **Calentamiento del motor**: consejos variados según la temperatura del refrigerante (frío, templando, óptima).
- **Termostato**: avisa si el refrigerante pasa de 75 °C y luego baja de 70 °C con el motor en marcha.
- **Sensor de rueda**: avisa si una rueda deja de dar velocidad mientras las otras sí.
- **Control de pinchazos** (desactivable): compara la velocidad de cada rueda con las otras tres en recta, sin frenar y a velocidad estable. Necesita una calibración con los neumáticos bien inflados, que se completa sola en uno o varios trayectos. Cada dos meses recuerda revisar las presiones.
- **Luces e intermitentes** (caja CANbus): testigo de luces encendidas y flechas de los intermitentes.

### Segundo plano
Con la app minimizada (por ejemplo, con el navegador GPS delante) sigue vigilando: muestra la notificación «Vigilar en segundo plano avisos y posibles fallos» y saca **avisos flotantes** de unos segundos sobre la otra app. Se puede desactivar en los ajustes.

### Códigos de avería
- **Motor**: códigos confirmados, pendientes, permanentes y los propios de GM guardados en la centralita, con descripción en español y gravedad; borrado de códigos.
- Estado para la ITV (monitores de preparación).
- **Resto de módulos** (ABS/ESP, carrocería, airbag, cuadro, climatizador, aparcamiento…): búsqueda GMLAN en el bus principal y, con adaptadores STN como el vLinker MC, también en el bus de confort.

### Avanzado (protegido con contraseña)
- **+ PID**: nombre, cabecera de la ECU (motor `7E0`, BCM `241`, ABS `243`), comando (`22` + identificador) y fórmula con los bytes A, B, C… de la respuesta, por ejemplo `(A*256+B)/100`. `{A:7}` lee un bit.
- Importar PIDs (CSV en formato Torque, de archivo o pegado) y exportar los tuyos.
- **Consola OBD** para enviar comandos a mano, **escáner de PIDs** y registro CAN de la pantalla.
- En una casilla: `N/D` = la ECU no devuelve ese dato, `T/O` = sin respuesta, `ERR` = la fórmula pide más bytes de los que llegan.

### Estadísticas
Estadísticas de uso **anónimas y opcionales** con [Aptabase](https://aptabase.com): se pregunta la primera vez y se pueden desactivar en los ajustes.

## Uso
- Empareja antes el vLinker en Ajustes → Bluetooth (PIN habitual: 1234).
- Con el contacto puesto (o el motor arrancado) pulsa **Conectar**. La app recuerda el adaptador y se reconecta sola al abrirla.
- La primera vez pregunta si la pantalla tiene módulo CANbus. En las pantallas de coche, el CANbus queda siempre activo.

Solo Bluetooth clásico (SPP). Los vLinker que solo usan BLE no están soportados.

## Compilar
1. Clona el repositorio y ábrelo en Android Studio (File → Open).
2. Deja que sincronice Gradle (la primera vez descarga lo necesario).
3. *Build Variants* → `githubDebug` y luego Build → Build APK(s).
4. Cada push a `main` lo compila GitHub Actions y publica una Release `v1.0.N` con `nando_OBD2.apk`. Las novedades de la Release salen del mensaje del commit.

## Dos versiones
- **github**: la que compila GitHub Actions y se actualiza sola desde Releases.
- **play**: para Google Play, sin autoactualizador. Versión = fecha y hora de compilación.
  En el PC: *Build → Generate Signed App Bundle* → variante `playRelease` → tu clave de Google.
  La clave (`.jks`) y `keystore.properties` nunca se suben a GitHub.

## Créditos de datos
- PIDs de la centralita Opel/GM (presión y temperatura de aceite, vida del aceite, FAP, regeneraciones, turbo): [OBDb](https://github.com/OBDb), licencia CC BY-SA 4.0, tal como los recoge [OpenOBD](https://github.com/Garcy99/OpenOBD) (licencia MIT).
- Descripciones en español de los códigos de avería y su gravedad: [OpenOBD](https://github.com/Garcy99/OpenOBD) (licencia MIT).
- Detalle de licencias en `THIRD_PARTY_NOTICES.md`.
