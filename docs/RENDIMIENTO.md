# Rendimiento en el teléfono

## SnapSeal 0.3 en el 21121210G

Mediciones del 21 de diciembre de 2026 UTC en Android 17, ARM64, páginas de 4 KiB y Wi-Fi. Se usó la versión de depuración de SnapSeal. La red, las cachés del sistema y el proveedor pueden cambiar los tiempos. Los registros solo contienen tiempos, etiquetas de prueba y recuentos.

### Pantalla de formatos frente a SnapTube

Se compartió [el mismo vídeo público de Blender](https://www.youtube.com/watch?v=aqz-KE-bpKQ) con cada aplicación en el mismo teléfono. Se observó el árbol de accesibilidad. En la aplicación de referencia no se solicitó guardar un archivo. La breve consulta de SnapSeal usó el adaptador. Una repetición inmediata puede usar la tabla que ya tiene en memoria. Las rondas se hicieron en momentos distintos.

| Aplicación y ronda | Ventana | Etiquetas de calidad | Dos tamaños visibles | Añadir a la cola | Opciones confirmadas |
| --- | ---: | ---: | ---: | ---: | ---: |
| SnapTube 7.70.0, 337 | 270 ms | 479 ms | 626 ms | — | — |
| SnapSeal, 343 | 94 ms | 140 ms | 1 118 ms | 239 ms | 3 917 ms |
| SnapSeal, 343, repetición | 92 ms | 135 ms | 135 ms | — | 135 ms |
| SnapSeal, 374 | 91 ms | 130 ms | 1 371 ms | 232 ms | 5 661 ms |
| SnapSeal, 374, repetición | 90 ms | 137 ms | 137 ms | — | 137 ms |
| SnapSeal, 446 | 93 ms | 253 ms | 1 146 ms | 253 ms | 2 981 ms |
| SnapSeal, 446, repetición | 92 ms | 136 ms | 136 ms | — | 136 ms |

Registro inicial y ronda con preparación anticipada. La hoja de SnapSeal muestra opciones de calidad antes de conocer sus tamaños. Añadir a la cola conserva la preferencia mientras llega la respuesta. La columna de opciones confirmadas mide en qué momento desaparecieron las indicaciones de espera y aparecieron al menos dos tamaños. El estado de la caché y la disponibilidad real de los enlaces en SnapTube no se pudieron determinar. Los guiones indican una etapa sin medir o que no apareció. Los datos no demuestran igualdad de velocidad del motor. En las muestras nuevas SnapSeal mostró primero las etiquetas y necesitó más tiempo para mostrar dos tamaños.

### Resolución y reproducción

- El motor sin la interfaz tardó una mediana de 3 171 ms en la ronda 343 y 3 301 ms en la 374. Cada ronda abrió tres instancias nuevas. En ambas aparecieron 30 opciones entre formatos y conversiones. Una prueba aparte leyó 16 384 bytes de una pista WebM.
- En la pantalla ampliada se eligió 1080p a los 1 096 ms. A los 4 049 ms se habían confirmado 30 opciones. A los 18 507 ms había 33. Si se recuerda la calidad y la etiqueta continúa disponible, se acepta la primera tabla. Si se ha pedido otro idioma o la fila ha desaparecido se consulta la lista completa.
- Las muestras de [Music y Shorts](MOTOR_YOUTUBE.md#formatos-en-dos-etapas) devolvieron listas en 2 650 y 2 321 ms. En [X](MOTOR_X.md#volver-a-abrir-el-selector), abrir dos veces el mismo vídeo de NASA tardó 802 y 73 ms desde cada toque. El resultado solo se reutilizó tras comprobar de nuevo la selección.

### Coste de consultar la página de YouTube

En una prueba aislada con el mismo vídeo público, Kotlin confirmó el acceso y la ficha en 977 ms. A continuación el adaptador habitual tardó 3 554 ms en devolver 30 opciones, una pista de audio y 157 entradas de subtítulos. Con la opción [`player_skip=webpage`](https://github.com/yt-dlp/yt-dlp/blob/master/README.md#youtube) terminó a los 1 507 ms sin una tabla válida. Los tiempos miden llamadas separadas y cada opción se probó una sola vez. Se descartó el cambio porque dejaba el selector sin resultados. La prueba se hizo en una copia temporal y no se activó esa opción en la aplicación.

### Preparación de la consulta opcional

Para un vídeo público individual se puede iniciar la carga de los módulos del adaptador mientras Kotlin lee el reproductor de la página. Hace falta que el adaptador esté habilitado y ya instalado. Solo se prepara un proceso a la vez. Espera sin enlace mediante [`--batch-file -`](https://github.com/yt-dlp/yt-dlp/blob/master/README.md#filesystem-options). Recibe una línea si el lector necesita la tabla y se mantienen los ajustes iniciales. Una respuesta suficiente de Kotlin, una restricción, la cancelación o tres segundos sin solicitud cierran esa preparación. La aplicación no mantiene un proceso de fondo entre aperturas.

En la prueba de equivalencia coincidieron las calidades, pistas, subtítulos y metadatos de las cuatro consultas. En la prueba sin enlace se cerró la entrada sin enviar ninguna dirección. Con una espera simulada de 300 ms la mediana pasó de 736 a 550 ms. Con 950 ms pasó de 1 420 a 1 144 ms. Cada grupo contiene cinco observaciones.

En las rondas 445 y 447 se invirtió el orden de las dos variantes, con cuatro consultas por ronda y un motor nuevo en cada una. Las ocho tablas incluyeron 30 opciones, 157 subtítulos y 16 combinaciones de vídeo, con alturas entre 144 y 2160. La marca `prepare` indica la variante elegida (0 o 1). Los tiempos de `adapter-page` y `adapter-input` se cuentan desde el arranque del proceso. El tiempo `adapter` mide la espera una vez solicitada la tabla.

| Mediana de cuatro consultas | En serie | Con preparación |
| --- | ---: | ---: |
| Primera estimación de tamaño | 669,5 ms | 662,5 ms |
| Espera de la tabla tras el lector | 2 095 ms | 1 792 ms |
| Tiempo total | 2 868,5 ms | 2 485 ms |
| Reapertura del mismo enlace en el motor | 7 ms | 6,5 ms |

La diferencia de medianas fue de 383,5 ms. La primera apertura con preparación tardó 3 758 ms en la segunda ronda y superó los tiempos en serie. La muestra permite estimar el coste de la preparación en esta red. No permite asegurar el mismo ahorro en cada apertura.

En una lectura aparte del documento público el primer bloque llegó en 222–755 ms y las ocho estimaciones de vídeo en 517–1 269 ms. El hilo de lectura consumió 179–190 ms de CPU. Las duraciones de lectura y CPU se solapan. En la renovación de una oferta dos consumidores de un enlace y su alias compartieron una comprobación de acceso y una tabla. Se canceló el primero antes de entregar la tabla al segundo. El segundo recibió las 30 opciones en ambos casos. La repetición con el nuevo lector de salida conservó esos recuentos. La prueba de cambio y restauración del idioma descartó la consulta antes de enviar el enlace al adaptador.

### Selección de subtítulos

En 60 pares de lecturas, se comparó la búsqueda del primer WebVTT válido con la lectura completa de los formatos disponibles para 157 idiomas. Con JSON3 antes de WebVTT la mediana pasó de 15,491 a 6,546 ms. Con WebVTT primero pasó de 5,022 a 4,764 ms. Con JSON3 como único formato pasó de 8,015 a 7,901 ms. Cada orden se midió 20 veces con los mismos datos sintéticos y se comparó la selección completa.

### Transporte y rendimiento local sin adaptador

En la ronda 404 se compararon siete pares de ejecuciones por caso alternando el orden. La tabla da la mediana entre las siete ejecuciones de cada tipo. Con siete observaciones, el p95 por el método del rango más próximo es el máximo. Los ensayos usan los mismos bytes y retardos locales por apertura o por lectura. Sirven para repetir la comparación sin depender de la conexión.

| Trabajo | En serie | Ventana de tres | p95 en serie | p95 con tres |
| --- | ---: | ---: | ---: | ---: |
| HLS, 25 ms por apertura | 610,23 ms | 259,02 ms | 716,85 ms | 295,25 ms |
| Archivo de 6 291 493 bytes | 492,89 ms | 192,45 ms | 516,96 ms | 218,40 ms |
| Fragmentos agrupados, de 19 a 7 solicitudes | 654,05 ms | 314,18 ms | 666,82 ms | 327,14 ms |

El límite de velocidad compartido de 64 KiB/s dio 1 513 ms para 98 304 bytes frente a 1 500 ms teóricos. La lectura de ocho manifiestos con concurrencia máxima de dos tardó 204,47 ms de mediana. Para cinco segundos de audio, la mediana de ocho conversiones fue de 102,91 ms para MP3, 144,66 ms para M4A y 105,02 ms para Opus.

### Trabajo de interfaz

En la prueba de inicio, cargar 1 000 tareas en el hilo principal ocupó una mediana de 75,91 ms. Al [cargar en segundo plano](INICIO_COLA.md) el trabajo inicial de la interfaz se redujo a 0,30 ms y la cola quedó disponible en 53,64 ms. Con la cola vacía los tiempos hasta tenerla lista fueron de 0,70 y 3,08 ms, respectivamente. La interfaz no espera a que termine la carga.

En 36 cambios de calidad la mediana para actualizar la vista fue de 4,44 ms. Al desplazarse por resultados, 160 pasos produjeron una mediana de 4,79 ms de trabajo y 11,25 ms hasta el fotograma medido. Las filas de resultados y los fotogramas individuales se registraron por separado.

## Mediciones de la versión 0.2

Pruebas del 19 y el 20 de diciembre de 2026 con dos dispositivos ARM64, Android 17 (API 37), páginas de 4 KiB y compilaciones de depuración de SnapSeal 0.2.0. La disponibilidad del proveedor y la carga del dispositivo cambian entre ejecuciones. Los datos de cada repetición no incluyen direcciones de medios, cuentas o títulos del usuario.

## Tiempo hasta la primera lista de YouTube en el 21121210G

En la ronda 195 se hicieron cinco consultas de cada tipo sobre la [muestra B](https://www.youtube.com/watch?v=aqz-KE-bpKQ). El teléfono usó Wi-Fi sin coste medido. Cada consulta creó una instancia del motor con la tabla de resultados vacía y comprobó de inmediato el mismo enlace y su alias corto. Las cinco consultas breves precedieron a las otras cinco. No se vació la caché del sistema ni se reinstaló el adaptador en cada medición. El percentil 95 por rango más cercano corresponde al máximo con una muestra tan pequeña.

| Etapa en ms | Breve, mediana | Breve, p95 | Completa, mediana | Completa, p95 |
| --- | ---: | ---: | ---: | ---: |
| Primeras estimaciones | 620 | 823 | 834 | 951 |
| Lectura inicial en Kotlin | 630 | 884 | 844 | 1 005 |
| Adaptador | 2 014 | 2 119 | 14 031 | 14 389 |
| Análisis JSON | 25 | 30 | 26 | 32 |
| Construcción de la tabla | 67 | 76 | 68 | 81 |
| Total hasta la oferta seleccionable | 2 749 | 3 124 | 15 145 | 15 476 |
| Repetición desde memoria | 7 | 9 | 10 | 33 |
| Alias corto desde memoria | 3 | 4 | 3 | 12 |

Las estimaciones se producen durante la lectura inicial. Se registraron 30 opciones en la primera tabla y 33 en la completa, contando las conversiones. Ambas ofrecieron ocho alturas de vídeo entre 144p y 2160p y anunciaron 157 pistas de texto. La tabla completa tenía tres opciones más de audio y una variante progresiva con sonido. En un ensayo aparte con la primera tabla se verificó la cabecera WebM de 16 384 bytes. El [motor de YouTube](MOTOR_YOUTUBE.md) explica qué consultas son aptas y qué operaciones siguen dependiendo del adaptador.

En el ensayo de la interfaz se abrió **Más formatos** a los 877 ms, se eligió 1080p a los 899 ms entre 15 estimaciones, se mostraron 30 opciones confirmadas a los 4 310 ms y 33 a los 19 011 ms. Se conservó la selección al volver a la hoja inicial. La cola no cambió. Solicitar las dos consultas en serie puede alargar el tiempo hasta la última opción. No se midió la resolución completa de SnapTube en este dispositivo.

En la repetición 219 se eligió 1080p a los 1 692 ms. Se confirmaron 30 opciones a los 5 128 ms y 33 a los 19 956 ms. La selección se mantuvo sin encolar el vídeo.

## Del manifiesto al archivo en el 21121210G

**Preparación del selector.** Se midió `Metadata.read` con el mismo manifiesto HLS ya analizado, 32 variantes de vídeo y 48 audios repartidos en cuatro grupos. Cada serie descarta las cuatro primeras llamadas y mide 32. En cada vuelta se comprobó que cada vídeo tenía su propia pista predeterminada y 12 idiomas compatibles. Los tiempos son de procesamiento local en modo de depuración. Excluyen la red y el dibujo de las vistas.

| Cambio | Mediana en ms, serie A / B | p95 en ms, serie A / B | Datos |
| --- | ---: | ---: | --- |
| Antes de los cambios | 12,84 / 14,58 | 33,17 / 73,44 | 215 · 215b |
| Validación de direcciones compartida por reproducción y transferencia | 12,51 / 11,86 | 57,76 / 65,56 | 216 · 216b |
| Campos y asociaciones de audio calculados una vez por pista | 8,68 / 9,87 | 48,47 / 49,88 | 218 · 218b |

La mediana bajó en ambas series. Las muestras de mayor latencia variaron entre rondas. El percentil 95 usa el valor de rango 31 entre 32. La misma prueba alternó respuestas simuladas de 75 y 10 ms para ocho manifiestos. Hizo ocho peticiones en el orden de publicación, con un máximo de dos abiertas a la vez.

**Transferencias controladas.** En la ronda 215 se alternó el orden de los dos modos de cada ensayo durante siete pares. Se comprobó el resultado binario. Las esperas se introdujeron localmente para comparar estrategias. Cada columna expresa la mediana y el p95 en milisegundos.

| Ensayo | Serie | Hasta tres simultáneas |
| --- | ---: | ---: |
| 18 segmentos HLS con 25 ms de espera | 605,80 / 730,65 | 255,27 / 275,09 |
| Rangos consecutivos, 19 solicitudes frente a 7 con agrupación | 650,68 / 682,25 | 324,44 / 336,15 |
| Archivo de tamaño declarado de 6 291 493 bytes | 484,15 / 493,48 | 190,96 / 195,11 |

El límite compartido de 64 KiB/s consumió 1 517 ms para 98 304 bytes, con un tiempo teórico de 1 500 ms. La conversión local de cinco segundos de material, descartada la primera vuelta por códec, dio medianas de 112,38 ms en MP3, 148,02 ms en AAC/M4A y 110,78 ms en Opus.

**Archivo público.** En cuatro transferencias del [MP4 de prueba de MDN](https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4), Kotlin completó 1 128 375 bytes en cada vuelta. La inspección tardó 583,70 ms en la primera y una mediana de 21,27 ms en las tres siguientes. Desde el inicio del guardado, el primer avance comunicado llegó entre 15,44 y 20,09 ms. La transferencia completa duró 130,34 ms en la primera y una mediana de 64,18 ms en el resto. Estas duraciones dejan fuera el tiempo que el usuario pasa eligiendo la calidad.

## Interfaz en el 21121210G

El primer fotograma apareció a los 149,70 ms en la primera creación de la actividad dentro de la instrumentación. La mediana de las siguientes nueve fue 30,12 ms y el p95 fue 41,22 ms. Abrir la biblioteca se midió en 18,77 y 22,61 ms respectivamente, y regresar en 4,10 y 4,22 ms. Esta medición no incluye el arranque de Android desde el lanzador.

Con 25 y 120 resultados, seis repeticiones por tamaño en orden alterno registraron 63 vistas en el primer fotograma de ambas listas. La mediana de tiempo hasta ese fotograma fue 38,95 y 37,27 ms, respectivamente. En las 160 operaciones de desplazamiento el tiempo hasta el fotograma tuvo una mediana de 11,50 ms y un p95 de 15,78 ms. En los 36 cambios de formato, la misma vista conservó la selección con una mediana de 3,19 ms y un p95 de 5,89 ms por cambio.

En las [pruebas de X](MOTOR_X.md) el vídeo de 33 s apareció entre cinco reproductores. La última prueba de selección y descarga se completó con el lector Kotlin, sin adaptador.

## Repetición local sin adaptador en el 21121210G

En la ronda 264 se usó el APK de depuración ARM64 con los códecs compilados desde las fuentes. Las tres comparaciones alternaron el orden y comprobaron los mismos datos de entrada en siete repeticiones por modo. Las demoras de la red de prueba son sintéticas. Las cifras no predicen la velocidad de un servidor público.

| Ensayo | Serie, mediana y p95 en ms | Optimizado, mediana y p95 en ms |
| --- | ---: | ---: |
| HLS con 25 ms por apertura | 612,30 / 669,77 | 254,26 / 326,22 |
| Archivo de 6 291 493 bytes por rangos | 490,13 / 508,57 | 184,34 / 210,45 |
| Fragmentos agrupados, de 19 a 7 solicitudes | 564,29 / 622,14 | 301,50 / 310,65 |

Los ocho manifiestos se leyeron con un máximo de dos consultas simultáneas. El límite compartido de 64 KiB por segundo completó 98 304 bytes en 1 509 ms para una duración teórica de 1 500 ms.

En una sesión de pruebas ya iniciada, la mediana y el p95 hasta el primer fotograma de la actividad fueron 31,94 y 39,15 ms. En listas de 25 y 120 entradas las medianas fueron 37,79 y 37,54 ms. Los 160 desplazamientos dieron una mediana de 11,50 ms y un p95 de 14,87 ms. En 36 cambios de calidad se mantuvo la misma vista, con una mediana de 4,56 ms y un p95 de 5,74 ms.

Las conversiones locales de la muestra de cinco segundos tuvieron medianas de 109,30 ms para MP3, 145,11 ms para M4A y 113,60 ms para Opus, con ocho repeticiones de cada códec.

### Comprobación de los datos transferidos tras los cambios en X

En la ronda 304 se repitieron seis pruebas sin adaptador ni tráfico externo en el mismo 21121210G. El modo por rangos utilizó el tamaño anunciado por la fuente sin un validador previo. Se comprobó la entrega de los 6 291 493 bytes, la igualdad del contenido con la entrada, las pistas de audio y vídeo y el final único del progreso. Las demoras de conexión y lectura se simularon en el transporte. La escritura, la sincronización y la decodificación se ejecutaron en el teléfono.

| Prueba con siete parejas de mediciones | En serie, mediana / p95 en ms | Tres lecturas simultáneas, mediana / p95 en ms |
| --- | ---: | ---: |
| HLS | 613,29 / 693,76 | 256,70 / 275,51 |
| Rangos con longitud declarada | 491,61 / 515,26 | 194,29 / 218,94 |
| Agrupación de fragmentos | 531,44 / 565,87 | 256,37 / 280,54 |

La agrupación redujo las peticiones de 19 a siete. La mediana de lectura de ocho manifiestos fue de 194,21 ms con dos consultas simultáneas como máximo. El control de ancho de banda de 64 KiB/s tardó 1 517 ms en transferir 98 304 bytes. Las medianas de conversión para MP3, M4A y Opus fueron de 108,97, 155,17 y 111,50 ms respectivamente, con ocho repeticiones de cada formato.

En la edición con compatibilidad, la prueba de arranque local 306 comparó dos formas de ejecutar la orden de versión del adaptador sin consultar una dirección web. Preparar los módulos tardó 191 ms. La primera ejecución tardó 1 532 ms desde el archivo y 1 234 ms con los módulos expandidos. En las tres parejas siguientes, con orden alternado, las medianas fueron de 847 y 242 ms respectivamente. Es una medición del inicio local. La conexión con el sitio y la identificación de los formatos se miden aparte.

## Mediciones anteriores en el Android

## Compartir un enlace de YouTube

Se abrieron las mismas dos publicaciones públicas desde Android mediante `ACTION_SEND`. La muestra A es [Big Buck Bunny](https://www.youtube.com/watch?v=YE7VzlLtp-4) y la B es [la edición de mayor resolución](https://www.youtube.com/watch?v=aqz-KE-bpKQ). La app de referencia instalada era SnapTube 7.69.0. La versión de los recursos analizados en el escritorio era 7.69.1. Al terminar cada medición de la referencia se cerró el selector sin pulsar el botón de descarga.

| Muestra B | Opciones visibles | Primeros tamaños | Se puede poner en cola | Formatos confirmados por SnapSeal |
| --- | ---: | ---: | ---: | ---: |
| SnapTube, primera observación de B | 250 ms | Sin medición | Sin medición | Sin medición |
| SnapTube, repetición de B | 260 ms | 260 ms, cuatro etiquetas | Sin medición | Sin medición |
| SnapSeal antes de separar preferencias, primer acceso | 15 578 ms | Sin medición | Sin medición | 15 578 ms |
| SnapSeal, consulta nueva con estimación y cola | 119 ms | 2017 ms | 2017 ms | 16 609 ms |
| SnapSeal, mismo proceso y resultado vigente | 106 ms | 106 ms | Disponible para descargar | 106 ms |
| SnapSeal con cola inmediata, primera prueba | 100 ms | 1118 ms | 191 ms | 14 846 ms |
| Reapertura | 99 ms | 99 ms | Disponible para descargar | 99 ms |
| SnapSeal con cola inmediata, segunda prueba | 107 ms | 1277 ms | 107 ms | 14 335 ms |
| Reapertura | 98 ms | 98 ms | Disponible para descargar | 98 ms |
| SnapSeal con preferencias ampliadas, QA138 | 110 ms | 1445 ms | 203 ms | 15 557 ms |
| Reapertura | 108 ms | 108 ms | Disponible para descargar | 108 ms |

- El registro completo incluye la muestra A y versiones intermedias. El cronómetro comienza antes de enviar el enlace. Se comprueba la interfaz accesible aproximadamente cada 80 ms. El primer fotograma de la animación puede dejar botones fuera de pantalla. Un guion indica que esa etapa no se midió o no se presentó. Se conservaron los datos de la ejecución anterior al cambio de interfaz como referencia de desarrollo.
- En SnapTube solo se observaron controles y tamaños visibles. No se conocen su caché interna, el origen de los tamaños ni el momento en que una fuente sería utilizable. En SnapSeal, la columna final indica que ya se interpretó una respuesta con formatos seleccionables. Un servidor todavía puede rechazar una petición posterior.
- Al abrir un enlace se pueden indicar preferencias. En la versión con compatibilidad, para un enlace público individual y sin preferencias de pista, subtítulo o calidad guardadas, la opción **Añadir a la cola** está disponible desde el primer momento. Se excluyen los enlaces explícitos a directos. Antes de recibir la respuesta el tamaño queda en blanco. Cuando llega una tabla parcial se deshabilita la cola para opciones sin estimación. La cola comparte la consulta en curso. Antes de guardar comprueba que exista exactamente la calidad elegida. Si falta, muestra un error. Al cambiar el acceso, las preferencias o la caducidad se vuelve a comprobar el origen.
- Las dos páginas de prueba describieron pistas pero carecían de direcciones directas utilizables por el lector Kotlin. Se usó el adaptador opcional para obtener la tabla de medios. **La primera resolución completa sigue tardando más que la aparición del selector de referencia.** El ensayo no mide la tasa de transferencia de SnapTube.

### Coste de resolución

En dos inspecciones sin resultado anterior, el lector nativo tardó 1313 y 774 ms, el adaptador 13 798 y 12 976 ms y la lectura JSON más la construcción de la lista 93 y 143 ms. Las marcas internas `adapter-*` cuentan desde el arranque del proceso y se solapan con el total `adapter`. Se registraron solo categorías y tiempos. El intervalo entre los últimos datos y la lista de reproducción rondó 10 s en ambas pruebas.

Al usar un lector de HTML progresivo, una inspección posterior obtuvo estimaciones en 1026 ms y formatos en 14 970 ms. El coste de la red varía. La ventaja comprobada del lector es poder terminar antes de recibir toda la página cuando ya se conoce el resultado. La prueba sintética de 500 kB deja más de 400 kB sin leer tanto al reconocer una restricción como al recibir un reproductor sin URL pública.

El ensayo de arranque comparó el mismo programa empaquetado con los módulos expandidos en el almacenamiento privado. Se ejecutó únicamente la orden local de versión. La expansión tardó 136 ms. Tras el primer uso, la mediana de tres rondas fue 866 ms con el archivo empaquetado y 204 ms con los módulos reutilizables. La caché de resultados en disco del adaptador permanece desactivada.

También se midió una consulta seguida del enlace corto de la misma publicación. La primera lectura necesitó 15 022 ms, la segunda 2 ms y la entrada por `youtu.be` 1 ms. Se verificó la identidad de la tabla de medios en memoria y la conservación del enlace que había enviado cada cliente. Las listas, Shorts, Music, directos, URL con parámetros desconocidos y sesiones privadas permanecen separados.

Con la nueva pantalla **Más formatos** se pueden elegir otras resoluciones cuando la primera respuesta incluye sus dimensiones y tamaños. La estimación no garantiza que la fuente entregue esa pista. Si la calidad elegida desaparece, el botón permanece deshabilitado hasta elegir otra. En la prueba de la pantalla ampliada se abrió B desde la actividad ya iniciada. Se pudo abrir **Más formatos** a los 916 ms y elegir 1080p a los 925 ms entre 15 preferencias con estimación. A los 15 352 ms se confirmaron 33 opciones de calidad, contenedor y conversión. Se comprobó que la pantalla de detalle era la misma, 1080p seguía seleccionado y la cola de tareas no había cambiado. Este ensayo observa las vistas de la aplicación cada 40 u 80 ms y mide desde la llamada al selector. Es una medición diferente del envío de un enlace entre aplicaciones.

## Inicio y resultados de búsqueda

Se comparó la construcción de la actividad principal y el primer fotograma enviado al compositor en un proceso instrumentado. Android ya había iniciado el proceso de la aplicación. Después de la primera apertura se hicieron otras nueve y se tomó la mediana. Los tiempos de biblioteca y de regreso miden la llamada síncrona al selector de pestaña.

| Ensayo de inicio | Primera creación | Primer fotograma | Primera apertura de Reproducir | Mediana de creación al volver a abrir | Mediana del primer fotograma | Mediana de Reproducir |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| QA127, vistas precargadas | 76,10 ms | 122,07 ms | 2,65 ms | 18,48 ms | 37,93 ms | 2,72 ms |
| QA129, pestañas bajo demanda | 37,46 ms | 107,41 ms | 19,10 ms | 8,81 ms | 36,90 ms | 6,73 ms |
| QA132, controles de la biblioteca bajo demanda | 33,11 ms | 90,81 ms | 10,69 ms | 9,06 ms | 35,66 ms | 3,98 ms |

El ahorro al iniciar traslada parte de la creación al primer acceso a la biblioteca. La repetición publicada de QA132 se ejecutó en una sesión de instrumentación independiente. Véanse los [cambios de la biblioteca](BIBLIOTECA.md#inicio-y-acceso-a-reproducir).

Para la lista de resultados se entregaron en memoria 25 o 120 títulos públicos simulados sin red ni portadas. Se alternó el orden durante seis rondas. Las medianas de las cinco posteriores al calentamiento abarcan desde la orden de carga hasta el fotograma enviado. Se verificaron el primer título y el último después de cada salto. La cifra de vistas cuenta la jerarquía adjunta del área desplazable en esos extremos, no la memoria ocupada.

| Lista | Primer fotograma con 25 | Vistas con 25 | Primer fotograma con 120 | Vistas con 120 | Salto al final con 120 |
| --- | ---: | ---: | ---: | ---: | ---: |
| QA134, filas precargadas | 46,55 ms | 403 | 210,79 ms | 1923 | 9,08 ms |
| QA135, lista virtualizada | 24,09 ms | 52 | 23,80 ms | 52 | 16,34 ms |
| QA139, tarjetas reutilizables | 25,60 ms | 55 | 24,60 ms | 55 | 17,03 ms |

El salto al final en la primera versión encuentra todo el contenido ya creado. Para medir desplazamiento continuo se avanzó el 55 % de la altura visible veinte veces y se volvió al principio en otros veinte pasos. Se comprobó la primera fila visible en cada paso y que el índice final fuera cero. De cuatro rondas se descartó la primera de cada versión. Quedaron 120 pasos por versión. La mediana de la llamada a `scrollListBy` pasó de 3,91 ms a 1,95 ms. Hasta el fotograma se midieron 12,45 y 10,59 ms de mediana y 18,48 y 12,23 ms de percentil 95. La prueba usa pasos discretos y espera el fotograma de cada paso.

La búsqueda real usa la conexión del teléfono. Entre otros resultados, el filtro de duración devolvió seis vídeos por debajo de cuatro minutos, se obtuvieron 40 comentarios y la pestaña Shorts reutilizó el resultado general en 2 ms. La disponibilidad y el orden pertenecen a cada proveedor.

## Cambio de calidad

Se alternaron tres pares de ejecuciones en los órdenes anterior/actual, actual/anterior y anterior/actual. En cada ejecución se realizaron 36 cambios entre dos vídeos y una pista de audio en la misma lista sintética de 21 filas. La versión anterior volvía a crear las filas. La versión ajustada cambia la selección y conserva los controles siempre que las opciones sigan siendo las mismas.

| Indicador | Anterior | Actual |
| --- | ---: | ---: |
| Mediana de 108 cambios síncronos | 29,235 ms | 1,807 ms |
| Percentil 95 de 108 cambios | 40,550 ms | 2,688 ms |
| Muestras de fotograma | 831 | 859 |
| Mediana de duración del fotograma | 6,271 ms | 5,396 ms |
| Percentil 95 del fotograma | 41,802 ms | 12,289 ms |
| Fotogramas de más de 16,67 ms | 97 | 1 |
| Informes de fotograma descartados | 0 | 0 |

Los cambios miden el tiempo de `performClick()`. Los fotogramas proceden de `Window.OnFrameMetricsAvailableListener`. La primera pareja aislada no mostró una mejora uniforme en la mediana de fotogramas. Se publican las tres parejas completas. El umbral de 16,67 ms es descriptivo y no presupone una frecuencia de pantalla fija. Los percentiles usan rango más próximo.

## Descargas

### MP4 público

Se usó [flower.mp4 de MDN](https://interactive-examples.mdn.mozilla.net/media/cc0-videos/flower.mp4) con el adaptador desactivado. Las cuatro ejecuciones obtuvieron 1 128 375 bytes. La primera inspección duró 179 ms y las tres siguientes entre 14,57 y 15,37 ms. Desde la confirmación hasta la primera señal de bytes hubo una mediana de 15,65 ms. La mediana de la descarga completa fue 224,21 ms. Se verificó en otra prueba la huella SHA-256 `0cd83d944a6ca7822b4a8306cecc60a36e859b041f6702c6a1ad9ead78924451`.

### HLS controlado

`NativePerformanceTest` procesa 18 segmentos de prueba, 116 184 bytes en total, con una espera artificial de 25 ms por petición. Se descarta una ronda de calentamiento y se alterna el orden. En las siete parejas, la mediana pasó de 535,09 ms con una conexión a 236,55 ms con una ventana de tres, un 55,8 % menos. La prueba compara el contenido byte a byte y cuenta las conexiones abiertas. Este resultado describe la reducción de esperas en condiciones controladas.

Una segunda serie de siete parejas dio 532,57 y 223,47 ms, respectivamente. Las dos series se conservan por separado.

### Varias listas en una publicación

El ensayo de manifiestos utiliza un transporte simulado en el teléfono con ocho respuestas alternas de 75 ms y 10 ms. La primera versión esperaba a que terminara cada pareja. El planificador actualizado asigna la siguiente lista al primer lector que queda libre. Se comprobó la identidad y el orden de las ocho URL, una lectura por entrada y un máximo de dos simultáneas. Se descartó una ronda de calentamiento por versión.

| Medida | Con espera por pareja | Con dos lectores independientes |
| --- | ---: | ---: |
| Mediana de ocho expansiones completas | 316,70 ms | 179,35 ms |
| Mediana de 32 construcciones de la tabla de formatos | 15,87 ms | 13,11 ms |
| Percentil 95 de construcción de formatos | 46,97 ms | 41,04 ms |

La primera fila supone una reducción del 43,4 % para esas latencias. Las otras dos miden por separado una tabla local de 32 variantes con 48 pistas de audio repartidas en cuatro grupos. Se reutilizaron los objetos de fuente y las traducciones de cada idioma dentro de cada documento. Se comprobó que las doce pistas del grupo correcto seguían disponibles para cada variante.

### HTTP por rangos

La sonda inicial debe confirmar una respuesta 206 y un ETag fuerte. En un archivo directo individual de al menos 4 MiB, sin límite de velocidad y con conexión sin coste medido, se admiten hasta tres intervalos paralelos. El motor comprueba el origen de cada intervalo, su longitud, el total y el ETag. Un cambio de versión obliga a descartar los tramos incompatibles. Las denegaciones de acceso son terminales. Al pausar se conservan los cursores sincronizados por tramo. Si al reanudar hay un límite, se continúa en serie.

En siete parejas, un MP4 de 6 291 493 bytes tardó una mediana de **447,10 ms en serie y 167,12 ms en paralelo**. La reducción fue del 62,6 %. Se utilizó vídeo sintético H.264 con AAC y una caja ISO BMFF de relleno. Cada lectura del transporte simulado añadió 4 ms, el búfer era de 64 KiB y el almacenamiento era el del teléfono. Se midió hasta la sincronización y el renombrado. Después del cronómetro se verificaron el contenido byte a byte, las dos pistas con MediaExtractor, el cierre de las conexiones y el progreso final único. No se extrapola esta reducción a una CDN real.

Cuando una página declara una longitud exacta y no hay una sonda anterior, se pide el primer tercio de la pista. El motor exige respuesta 206 del mismo origen, tamaño coherente, ETag fuerte y cabecera multimedia válida antes de abrir los demás tramos. Usa esa respuesta para el primer tramo. Si el servidor ignora el rango y entrega 200, la misma respuesta pasa al escritor en serie. Una estimación de tamaño no activa esta vía.

En otras siete parejas con tamaño declarado, la mediana pasó de **428,26 a 160,92 ms** en el mismo montaje controlado. La primera respuesta proporcionó el ETag y los otros dos intervalos lo incluyeron como condición. Las tres conexiones leyeron en conjunto exactamente 6 291 493 bytes en cada ronda. También se probaron límites de red, cambios de versión, respuestas que ignoran el rango, cancelación y reanudación con una nueva sonda.

### Límite de velocidad compartido

`BandwidthDeviceTest` inició en paralelo un MP4 y una lista HLS con un transporte de memoria, sin utilizar Wi-Fi ni el servidor de ningún sitio. Juntos sumaban 98 304 bytes. Con 64 KiB/s, tardaron 1502 ms frente a 1500 ms teóricos. Una tercera descarga inició a 16 KiB/s. Al restaurar la velocidad ilimitada terminó en 2 ms. Se compararon todos los bytes y se restauró el ajuste previo. El presupuesto de Kotlin no regula el tráfico del reproductor, el navegador ni las peticiones de metadatos. Los procesos de transferencia del adaptador reciben su propio límite al iniciarse.

### Repetir las pruebas

Después de compilar e instalar los paquetes de depuración, selecciona un teléfono desbloqueado y en reposo. Estos ejemplos ejecutan solo las pruebas indicadas. El último usa la red para leer una publicación pública en SnapSeal.

```powershell
$runner = 'org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner'
$prefix = 'org.snapseal.nativeapp.'
adb -s $serial shell am instrument -w -e class "${prefix}HomeTimingTest" -e homeTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}FeedPerformanceTest" -e feedTiming true -e scrollTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}BandwidthDeviceTest" -e rateTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}FormatPerformanceTest" -e formatTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}NativePerformanceTest" -e benchmark true $runner
adb -s $serial shell am instrument -w -e class "${prefix}ManifestPerformanceTest" -e manifestTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}NativeRangePerformanceTest" -e rangeTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}NativeRangePerformanceTest" -e rangeTiming true -e declaredTiming true $runner
adb -s $serial shell am instrument -w -e class "${prefix}PublicFormatComparisonTest" -e compareFormats own -e fresh true -e repeatOwn true $runner
```

Los informes numéricos se obtienen con `adb exec-out run-as org.snapseal.nativeapp.qa cat cache/performance.tsv` y el nombre de cada informe. La prueba de comparación emite sus tiempos por la salida de instrumentación. La consulta externa a SnapTube requiere pedirla por separado con `compareFormats reference`. Puede quedar una visita en el historial de la aplicación de referencia.

## Conversión local en ARM64

La serie completa incluye 72 conversiones. `MediaToolsDeviceTest` genera seis segundos de PCM estéreo de 48 kHz con tres frecuencias. Se recorta el intervalo de 500 a 5500 ms y se pide un caudal de 128 kbit/s. Cada serie incluye una primera pasada por los tres codificadores y siete rondas en orden rotatorio. Las medianas excluyen la primera pasada. El cronómetro abarca la creación del proceso y la conversión local. Se comprueba la duración por separado en Android y se verifica que el original no cambió.

| Formato | Bibliotecas de los AAR, QA117 | Herramientas locales, QA118 | Compilación limpia, QA122 | Reducción entre QA117 y QA122 |
| --- | ---: | ---: | ---: | ---: |
| MP3 | 183,737 ms | 85,839 ms | 90,818 ms | 50,6 % |
| M4A | 331,457 ms | 119,958 ms | 110,496 ms | 66,7 % |
| Opus | 204,069 ms | 86,735 ms | 86,741 ms | 57,5 % |

El primer conjunto usa las bibliotecas anteriores ya extraídas en el teléfono. El segundo usa la edición Kotlin y el tercero la edición con compatibilidad. Ambas compilaciones de FFmpeg se ejecutan directamente desde el directorio de bibliotecas instaladas por Android. No intervienen Python ni el adaptador en estas conversiones. Los nuevos archivos duran 5040 ms para MP3 y 5000 ms para M4A y Opus según el lector del dispositivo. Los resultados miden velocidad y validez del contenedor. No se hizo una prueba perceptiva de calidad ni una conversión equivalente en SnapTube.
