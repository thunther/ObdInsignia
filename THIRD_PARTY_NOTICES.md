# Avisos de terceros

## OpenOBD — licencia MIT
https://github.com/Garcy99/OpenOBD

nando_OBD2 incluye datos de OpenOBD:
- `app/src/main/assets/dtc/generic.es.tsv`: descripciones en español de los códigos de avería genéricos (SAE J2012).
- `app/src/main/assets/dtc/severity.tsv`: gravedad orientativa de los códigos (extraída de su `causes.tsv`).
- Las definiciones de PIDs de la centralita GM de `Pids.kt`.

Copyright (c) OpenOBD — copia aquí la línea "Copyright (c) …" exacta del archivo LICENSE original:
https://github.com/Garcy99/OpenOBD/blob/main/LICENSE

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## OBDb — licencia CC BY-SA 4.0
https://github.com/OBDb — base de datos abierta de parámetros OBD, escrita por voluntarios y patrocinada por Clutch Engineering.
https://creativecommons.org/licenses/by-sa/4.0/

nando_OBD2 incluye datos de OBDb:
- Los PIDs de la centralita GM de `Pids.kt`.
- Los perfiles por marca de `app/src/main/assets/obdb/*.json` (grupo VAG, Stellantis, Renault-Dacia, Toyota,
  Hyundai-Kia, Ford, Nissan, BYD, MG, Mercedes-Benz, Volvo y Mazda), generados con `tools/obdb_import.py` a partir
  de los repositorios de cada marca (`signalsets/v3/default.json`). Cambios hechos: se conservan solo los datos que la
  app sabe pedir (CAN de 11 bits, servicios 22 y 21), cada dato se reescribe como fórmula de la app y los nombres más
  habituales se traducen al español.

Esos datos adaptados se distribuyen con la misma licencia CC BY-SA 4.0.
