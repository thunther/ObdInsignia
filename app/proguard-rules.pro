# Reglas de R8 para la versión de Google Play.
# Prudentes: se conserva entero el código de la app (usa reflexión con la radio
# TopWay y receptores del sistema); R8 sigue quitando lo que no se usa de las librerías.
-keep class es.nando.obdinsignia.** { *; }

# Estadísticas anónimas (Aptabase)
-keep class com.aptabase.** { *; }
-dontwarn com.aptabase.**

# Clases que solo existen en la radio TopWay (se cargan por reflexión)
-dontwarn android.tw.john.**

# Informes de fallos legibles
-keepattributes SourceFile,LineNumberTable
