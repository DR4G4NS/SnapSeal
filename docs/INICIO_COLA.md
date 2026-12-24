# Carga de la cola al abrir SnapSeal

Al abrir Inicio o recibir un enlace, la actividad puede presentar la barra de navegación y el selector mientras se lee la cola. El contador permanece oculto durante esa lectura. Cuando la actividad está visible y tiene los registros, comprueba si hay descargas esperando a la red y observa el número de archivos nuevos.

[QueueLoader](../app/src/main/kotlin/org/snapseal/nativeapp/Downloads.kt) conserva una única instancia de `Downloads` por proceso. La primera lectura solicitada desde [Inicio](../app/src/main/kotlin/org/snapseal/nativeapp/MainActivity.kt) se ejecuta en `Dispatchers.IO`. La actividad comprueba si la misma instancia ya está disponible sin iniciar el análisis dentro de la vista. El servicio, una notificación de archivo y la apertura de la biblioteca requieren la cola completa y pueden esperar si son los primeros en pedirla. Las actualizaciones posteriores se siguen haciendo en el hilo principal.

Se mantienen el formato de las preferencias, las migraciones, los estados de espera y [la recuperación privada](PAUSAS_PRIVADAS.md). No hay una cola provisional que luego se sustituya por el contenido del disco.

## Resultados del 21121210G

QA374 completó las tres pruebas de arranque de la cola en Android 17. Con 1 000 registros, la mediana del trabajo inicial en el hilo de interfaz pasó de **52,901 a 0,340 ms**. Los datos completos estuvieron disponibles algo más tarde, a los 57,693 ms frente a 52,905 ms. Con la cola vacía, cambiar de hilo añadió tiempo a la espera de los datos.

Las 42 mediciones de la cola corresponden a una única compilación de depuración. Cada celda muestra la mediana y el p95 en milisegundos. Con siete repeticiones por ruta y tamaño, el p95 por rango más cercano coincide con el máximo.

| Filas | Trabajo inicial al leer en la interfaz | Trabajo inicial al leer en segundo plano | Cola disponible al leer en la interfaz | Cola disponible al leer en segundo plano |
| ---: | ---: | ---: | ---: | ---: |
| 0 | 0,463 / 1,126 | 0,504 / 1,186 | 0,474 / 1,153 | 2,165 / 3,854 |
| 250 | 36,539 / 84,785 | 0,419 / 1,192 | 36,546 / 84,796 | 33,788 / 36,390 |
| 1 000 | 52,901 / 111,273 | 0,340 / 0,693 | 52,905 / 111,280 | 57,693 / 65,369 |

En diez aperturas de la actividad en QA372, con la cola ya preparada y el proceso iniciado, el primer fotograma se entregó con una mediana de **30,13 ms** y un p95 de **34,91 ms**. Los tiempos de creación de la actividad, primera apertura de Reproducir y regreso a Inicio tuvieron medianas de 7,44, 19,72 y 2,75 ms respectivamente. El ensayo precedió al cambio que trasladó la consulta de duplicados de la descarga al hilo de trabajo.

## Qué miden las pruebas

- [QueueStartupTest](../app/src/sharedTest/kotlin/org/snapseal/nativeapp/QueueStartupTest.kt) simula la cancelación del primer observador mientras una segunda actividad y un consumidor síncrono esperan. Comprueba que el contador no bloquee, que todos reciban los mismos registros y que se conserven los cambios y el progreso. También cubre el acceso inmediato y la migración con el historial de origen desactivado.
- [QueueBadgeHostTest](../app/src/hostTest/kotlin/org/snapseal/nativeapp/QueueBadgeHostTest.kt) abre la actividad en Robolectric con 17 registros sintéticos. Comprueba que el contador se actualice al recibir la cola, conserve la vista al volver a seleccionar Inicio y se oculte cuando los archivos figuren como leídos. La biblioteca permanece sin abrir.
- [QueueStartupTimingTest](../app/src/androidTest/kotlin/org/snapseal/nativeapp/QueueStartupTimingTest.kt) se habilita con `queueTiming=true`. Compara dos rutas que usan las mismas preferencias sintéticas y el mismo decodificador. Para 0, 250 y 1 000 filas descarta la primera pareja y alterna el orden de las siete siguientes. Cada llamada vuelve a crear la cola y comprueba los registros recuperados y el contador. Las preferencias ya están cargadas en memoria.
- El informe `cache/queue-startup-times.tsv` registra el número de filas, la ronda, la ruta, los milisegundos de trabajo inicial en el hilo principal hasta la primera suspensión o el retorno (`initialMainMs`) y el tiempo transcurrido hasta tener todos los registros en ese hilo (`queueReadyMs`). Los dos intervalos comienzan en el mismo instante y se solapan. Desplazar el análisis a otro hilo puede aumentar el tiempo total y a la vez permitir que la interfaz responda antes.

[HomeTimingTest](../app/src/androidTest/kotlin/org/snapseal/nativeapp/HomeTimingTest.kt) comprueba la cola antes de instalar el cronómetro para descartar descargas o avisos pendientes. Sus datos del primer fotograma excluyen por tanto la lectura inicial de la cola. La prueba sintética tampoco mide el arranque de Android, la lectura física del XML, el primer fotograma ni la resolución de formatos de un proveedor.
