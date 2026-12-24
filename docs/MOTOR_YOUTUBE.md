# YouTube, Shorts, Music, listas y comentarios

Los lectores de SnapSeal son Kotlin/JVM. Interpretan datos públicos de la página elegida y mantienen los resultados en memoria. Funcionan sin ejecutar scripts de la página, importar sesiones ni iniciar procesos externos. La interfaz de la aplicación decide qué hacer cuando un lector devuelve `null`.

## Referencias funcionales

Se compararon las funciones visibles de SnapTube con los nombres de las interfaces y vistas de la descompilación. El código de SnapSeal se escribió a partir de esas funciones y de las estructuras que ofrecen las páginas públicas. Los ejemplos de prueba son sintéticos.

| Referencia local | Función que cubre SnapSeal |
| --- | --- |
| `snaptube-analysis/jadx/sources/com/snaptube/dataadapter/IBaseYouTubeDataAdapter.java` y `model/VideoWatchInfo.java`, `Video.java`, `CaptionTrack.java` | Información del vídeo, autor, duración, elementos relacionados y pistas de texto. |
| `model/Tab.java`, `Playlist.java` y `MusicPlaylist.java` | Pestaña elegida, cabecera y orden público de los elementos de una lista. |
| `model/CommentSection.java`, `CommentThread.java`, `Comment.java` y las operaciones de lectura de comentarios, hilos y respuestas en la interfaz del adaptador | Orden del servicio, relación entre comentario y respuestas, autor, reacciones y recuentos. |
| `snaptube-apktool/res/layout/card_grid_playlist.xml`, `card_playlist_info.xml`, `card_channel_about_header.xml` y `fragment_video_playlist.xml` | Portada, título, recuento, perfil del canal y filas que se cargan por páginas. |
| `snaptube-apktool/res/layout/card_comment.xml`, `card_empty_comments.xml` y `no_comment_data_tips_view.xml` | Datos de una fila de comentario y ausencia de contenido público. |
| `extractor/pluginlib/models/Format.java`, líneas 256–257, 280–281, 437 y 460 | La calidad que aparece en el selector y la altura real del archivo se conservan por separado. |

## Vídeo y música

`NativeYouTube.supports` reconoce enlaces de reproducción HTTPS de YouTube, Music y Shorts, enlaces breves, directos y páginas insertadas. Exige un ID de vídeo válido, descarta parámetros ajenos al vídeo y limita las redirecciones al mismo ID. `NativeYouTube.details` obtiene su ficha. `inspect` aplica el mismo lector a una página ya disponible. `initialData` lee el objeto JSON con los datos de la página para los lectores de búsquedas, canales y comentarios. El límite de la página es de 4 000 000 de bytes y el de anidación para los literales es de 96 niveles.

`NativeYouTubeMetadata.kt` lee la ficha del vídeo solicitado, fecha, visitas, autor, miniatura, avatar y estado de directo. Los capítulos proceden de los marcadores de reproducción, del panel de capítulos o de marcas en la descripción que empiezan en cero y contienen al menos dos entradas válidas. Las pistas manuales y automáticas conservan la URL HTTPS que publicó el servicio y la indicación de su formato. Los metadatos de una página Music que solo ofrece una tarjeta Open Graph pueden dar título y portada. El motor comprueba que la tarjeta corresponda al mismo vídeo.

Cuando Music devuelve solo una ficha, `NativeYouTube.details` sigue haciendo una lectura. Para solicitar formatos o revalidar la cola, `youtubeMusicCard` comprueba que haya una sola URL canónica y una sola `og:url` de YouTube Music, ambas idénticas a la página solicitada, título, tipo de vídeo o canción y nombre del sitio. Si falta una comprobación o hay restricciones, se detiene. Con el modo restringido también debe constar que la ficha es apta para familias.

Una ficha válida permite consultar una sola página pública `www.youtube.com/watch` con el [mismo identificador de vídeo](https://developers.google.com/youtube/data/reference/rest/v3/videos). La respuesta debe confirmar el ID y el título, el estado `OK` y, cuando la ficha publique duración, una diferencia máxima de un segundo. Se descartan estrenos pendientes, directos y versiones distintas de la canción. Los resultados conservan la dirección de Music. Se usa únicamente el archivo o el manifiesto que ofrezca el reproductor confirmado.

`NativeYouTubeRelated.kt` examina el bloque `secondaryResults` de escritorio y la sección `related-items` del diseño móvil. La referencia local `dataadapter/youtube/BaseYoutubeDataAdapter.java` (1018–1030, 2082–2093) separa esos bloques de los comentarios y la lista en reproducción. SnapSeal conserva hasta 120 vídeos únicos de entre 400 filas de la página recibida. Reutiliza el lector de tarjetas públicas para conservar el canal, las visitas, el avatar y las señales de directo cuando figuran en la tarjeta. Excluye el vídeo en curso, elementos privados, identidades contradictorias y vídeos no reproducibles. En modo restringido también descarta los marcados como no aptos.

El lector de relacionados no solicita páginas adicionales ni usa cursores de continuación. `NativeYouTubeRelatedTest` simula una página con 60 vídeos y un cursor, comprueba una única lectura y verifica la separación de anuncios, menús, comentarios y listas. El reproductor permite [desplegar los resultados por bloques](REPRODUCTOR.md) y abrir una búsqueda ordinaria al agotarlos.

`NativeYouTube.extract` devuelve una ficha con una o más fuentes públicas válidas. `NativeYouTubeFormats.kt` lee las URL directas de los formatos progresivos y adaptativos. Conserva el identificador `itag`, el idioma y, cuando varias pistas de audio comparten identificador, distingue las alternativas por el identificador público de la pista. Indica la resolución, los códecs, la cadencia, el caudal y el tamaño disponible o estimado. Un directo solo se ofrece cuando la página publica su manifiesto HLS. El [lector HLS](MOTOR_HLS.md) valida las variantes y el contenido.

**Shorts y calidad.** Para una oferta de reproducción, el lector termina al validar el reproductor del Short. Conserva portada, subtítulos, capítulos de la descripción y datos de la página que ya hayan llegado. Omite el menú y las recomendaciones posteriores. Pedir la ficha completa mantiene el recorrido de los datos posteriores. Los tamaños aproximados y los archivos usan la misma clase de resolución publicada. Un vídeo de 360 × 640 se muestra como 360p y una versión de 608 × 1080 que el reproductor llame 480p se ofrece como 480p. Para una tabla vertical del adaptador se consulta la indicación de calidad en `format_note` y se usa la dimensión menor si falta la etiqueta. La altura física sigue disponible para comprobar la representación DASH.

**Pistas y tamaños.** Cuando faltan los identificadores de doblaje, se conserva el código de idioma válido de cada pista. En un mismo contenedor se prioriza la pista marcada como principal al ordenar las ofertas. Dos pistas del mismo `itag` con el mismo contenedor, códec, tasa de audio, canales y frecuencia de muestreo permiten cambiar el idioma del audio original. La selección se guarda por identificador e idioma. Al renovar una oferta se comprueba de nuevo el idioma elegido. Si desaparece, se requiere una selección válida. Las estimaciones de archivo y la vista previa usan la duración de la pista en milisegundos cuando está disponible y distinguen el tamaño exacto de una estimación. Los subtítulos que declaren un ID distinto o duplicado se excluyen.

Las fichas informativas pueden contener `formats` vacío. Si falta una fuente reproducible, `extract` devuelve `null`. Los formatos protegidos o indirectos no se usan. Si solo hay DRM identificado, se comunica `ProtectedMedia`. El lector no modifica firmas ni parámetros de las fuentes, ni descifra datos protegidos. Las páginas privadas, los bloqueos, las exigencias de autenticación y los cambios de estructura pueden impedir que se obtenga un resultado.

## Lectura de documentos grandes

`NativeYouTubeDocument.kt` usa [StreamParser de jsoup](https://jsoup.org/cookbook/input/streamparser-dom-sax). El lector anterior creaba el árbol completo con `Jsoup.parse`, recorría todos los elementos `script` y materializaba su texto antes de localizar el JSON. Ahora cada petición tiene un lector propio. Procesa los elementos conforme se cierran, reutiliza el texto del nodo de datos cuando está disponible y se detiene en cuanto tiene la respuesta necesaria. Descarta los scripts revisados y libera las ramas terminadas cuando ya no necesita la tarjeta Open Graph.

El lector distingue entre declaraciones de nivel superior, cadenas, comentarios y plantillas. Omite scripts con URL externa, tipos ajenos a JavaScript y contenido de documentos anidados. Si el HTML coloca un script entre `</head>` y `<body>`, espera a que jsoup complete su contenido antes de retirarlo. Una denegación explícita del reproductor prevalece sobre una configuración anterior y la vista previa. Cuando los datos de la página preceden al reproductor, el lector aplaza su análisis hasta validar el ID y el estado del vídeo. Las rutas de búsquedas, canales, listas y comentarios siguen usando `NativeYouTube.initialData`.

### Medición A/B de la JVM

La prueba usó Kotlin 2.2.10 para JVM 17 en OpenJDK 21, jsoup 1.22.2 y org.json 20250517. Se cargaron la versión anterior y la nueva en cargadores de clases separados dentro de la misma JVM con `-Xms384m -Xmx384m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC`. Las cinco entradas ASCII se generan en `NativeYouTubeDocumentSamples.kt`. Antes de cronometrar se comprobó la equivalencia de los JSON o la ausencia de resultado en ambas versiones.

Cada caso incluyó 18 calentamientos por versión y 51 pares de lecturas sobre la misma cadena, alternando cuál iba primero y rotando los casos. Las medianas del tiempo de lectura se midieron con `System.nanoTime`. Los MB son millones de bytes asignados por el hilo durante una lectura, medidos con `ThreadMXBean`. La generación del HTML y las comprobaciones quedaron fuera del intervalo.

| Página sintética | Caracteres | Tiempo anterior | Tiempo nuevo | MB anteriores | MB nuevos |
| --- | ---: | ---: | ---: | ---: | ---: |
| 700 resultados al principio | 2 241 066 | 19,99 ms | 8,45 ms | 20,19 | 5,34 |
| Los mismos resultados al final | 2 241 066 | 19,95 ms | 20,55 ms | 20,19 | 16,11 |
| Vídeo, reproductor y relacionados | 2 318 038 | 24,72 ms | 16,26 ms | 21,30 | 11,69 |
| Vídeo con inicio de sesión obligatorio | 2 318 050 | 14,53 ms | 1,83 ms | 18,37 | 0,95 |
| Music con tarjeta Open Graph | 1 789 794 | 14,43 ms | 14,10 ms | 13,96 | 10,81 |

La mejora de tiempo fue clara con los datos al principio, con el vídeo y con el rechazo temprano. Cuando el JSON estaba al final, la nueva versión ganó 24 de 51 pares y la mediana empeoró 0,60 ms. En esa posición tiene que recorrer casi todo el documento. El cambio se conserva por la reducción de asignaciones en los cinco casos y el ahorro en las consultas que terminan antes.

Estas cifras describen el análisis local en PC. No miden la memoria máxima, la red ni el tiempo de lanzamiento en un teléfono. En la lectura de vídeos por red, `NativeWeb.document` entrega un `Reader` acotado a `NativeYouTubeDocument`. Puede cerrar la respuesta antes de recibir toda la página y mantiene el límite de 4 000 000 de bytes. Las pruebas anteriores usan cadenas en memoria. La [medición en Android](RENDIMIENTO.md) incluye una consulta por red y la salida temprana en documentos sintéticos. Las pruebas automatizadas comprueban los resultados y el aislamiento, sin imponer umbrales de tiempo dependientes del equipo.

En otra ejecución aislada pasaron las 31 pruebas de `NativeYouTubeTest`, `NativeYouTubeDocumentTest`, `NativeSearchTest`, `NativeChannelTest` y `NativeCommentTest`. Una comprobación separada en la red pública volvió a obtener 597 segundos y 20 relacionados para Big Buck Bunny, tres tarjetas del canal, tres comentarios solicitados y el título de Music.

### Repetir la medición de Shorts sin red

`NativeYouTubeShortsBenchmarkTest` genera un reproductor, una hoja de estilos y un menú ficticios en memoria. Usa la misma página y las mismas clases Kotlin en las dos rutas. La consulta de la ficha completa lee los datos posteriores. La consulta de reproducción se detiene después del reproductor. Cada pareja comprueba que el JSON resultante sea idéntico y que la lectura de reproducción ahorre más de 500 000 bytes. El tiempo nunca decide si pasa la prueba.

En Windows se puede ejecutar desde la raíz de SnapSeal-Native con JDK 21, el SDK y las dependencias de compilación disponibles.

```powershell
$anterior = $env:SNAPSEAL_SHORTS_BENCH
try {
    $env:SNAPSEAL_SHORTS_BENCH = '1'
    .\gradlew.bat -PhostTests=true -PnativeOnly=true :app:testDebugUnitTest --tests "org.snapseal.nativeapp.NativeYouTubeShortsBenchmarkTest" --rerun-tasks
    Select-String -Path "app/build/test-results/testDebugUnitTest/TEST-*NativeYouTubeShortsBenchmarkTest.xml" -Pattern "Shorts (details|playback|pairs)"
} finally {
    $env:SNAPSEAL_SHORTS_BENCH = $anterior
}
```

En Linux o macOS se usa la misma variable de entorno.

```sh
SNAPSEAL_SHORTS_BENCH=1 ./gradlew -PhostTests=true -PnativeOnly=true :app:testDebugUnitTest --tests org.snapseal.nativeapp.NativeYouTubeShortsBenchmarkTest --rerun-tasks
grep -E "Shorts (details|playback|pairs)" app/build/test-results/testDebugUnitTest/TEST-*NativeYouTubeShortsBenchmarkTest.xml
```

Sin la variable se ejecuta una sola pareja. Con `SNAPSEAL_SHORTS_BENCH=1`, se alterna el orden durante 18 parejas de calentamiento y 51 medidas. Se informa de las medianas de tiempo y memoria asignada por el hilo. El valor `-1` indica que la JVM carece del contador de asignaciones. No se guardan páginas, identificadores ni enlaces de vídeo.

Con las clases depurables de QA326 se ejecutó la prueba en una JVM independiente de OpenJDK 21 con `-Xms192m -Xmx192m -XX:ActiveProcessorCount=1 -XX:+UseSerialGC`, jsoup 1.22.2 y org.json 20251224. La consulta de reproducción terminó antes en las 51 parejas.

| Modo del lector | Bytes consumidos de la entrada | Mediana por lectura | Bytes asignados por lectura |
| --- | ---: | ---: | ---: |
| Ficha completa | 1 520 418 | 5,538 ms | 10 393 480 |
| Reproducción del Short | 868 352 | 2,476 ms | 4 932 112 |

Estas cifras corresponden al análisis de HTML sintético sin comprimir en el PC. La transferencia real depende de la compresión, la red y el servidor. No miden el tiempo de apertura del selector en el teléfono.

## Comprobación de fuentes y acceso

Una calidad publicada describe una pista. Para abrir el archivo hace falta además una URL HTTPS explícita y reproducible. Los enlaces de reproducción siguen el texto original, sin alterar parámetros. Si la tabla solo contiene descriptores de calidad y un servicio de transporte opaco, el lector termina antes de decodificar los relacionados. Cuando se pide la ficha, conserva el título, los capítulos, los textos y las recomendaciones aunque no haya archivo. Ante una URL DASH explícita de vídeo bajo demanda, sin HLS y con una tabla vacía, solo de audio o solo de imagen, el despachador puede validar el manifiesto estático con `NativeDash`. Esta vía excluye los directos y las ofertas que solo tienen DRM.

Cuando el reproductor confirma el ID y declara pistas reconocibles pero no publica archivos, `NativeYouTube.resolve` puede ofrecer el **reproductor oficial** en el selector. La opción conserva la dirección canónica. En Music abre la página que confirmó la pista. Se excluyen solicitudes de cola, respuestas ajenas, fichas sin reproductor, estrenos, DRM y páginas con una denegación. Con la compatibilidad activa, la app también puede pedir una tabla de formatos antes de conservar esa opción. Si hay una redirección a una pantalla de consentimiento o de acceso, el lector la comunica y se detiene.

En la prueba pública de escritorio QA322, el vídeo normal exigió acceso, Music ofreció el reproductor oficial y el Short anunció una fila de vídeo. La solicitud de comprobación de ese archivo recibió HTTP 403. No se verificó una descarga para ninguna de las tres publicaciones.

`YouTubeAccessDenied` diferencia un vídeo privado, inicio de sesión, verificación de edad, confirmación de acceso y modo restringido. El lector interpreta señales estructuradas del reproductor, incluso si la denegación llega sin título o sin ficha. También detiene una redirección explícita a inicio de sesión antes de seguirla. Una respuesta ajena al ID, un estado ausente y un directo fuera de línea no se clasifican como denegaciones. Si el modo restringido está activo, se aplica `YouTube-Restrict: Strict` y se descarta una indicación negativa de contenido familiar. Una tarjeta de Music sin reproductor solo puede indicar restricciones si identifica el mismo vídeo.

La cola usa `NativeYouTube.checkAccess` para volver a comprobar la página cuando una selección ha caducado o la descarga se reanuda sin pasar por una resolución nativa actual. La comprobación omite relacionados, archivos y vistas previas. Una selección reciente de `NativeOffers` solo es reutilizable bajo la misma política de acceso, idioma y compatibilidad. Las señales de DRM conservan su propio error.

## Vista previa del tamaño

El parámetro opcional `onPreview` de `NativeYouTube.extract` recibe una vez, como máximo, los números de `YouTubePreview`. Se calculan en memoria con la misma respuesta HTML. No se envían fuentes, identificadores de pista o selectores. La pantalla distingue las preferencias de las fuentes confirmadas. En enlaces individuales compatibles se puede poner en cola una preferencia y abrir **Más formatos** con las dimensiones que ya se conocen. Antes de guardar, la cola exige una coincidencia de la calidad solicitada. Si la selección desaparece con la lista final abierta, el botón queda desactivado hasta que se elija otra calidad. La llamada se omite para ID ajenos, directos, estrenos pendientes, estados distintos de `OK`, vídeos privados, faltas de autorización o tablas con cualquier pista protegida.

- Se usa `contentLength` cuando existe. Si falta, se multiplica el caudal medio en bits por segundo por la duración en milisegundos y se divide entre 8 000. En ausencia de caudal medio se usa el nominal. El tiempo de pista tiene prioridad sobre la duración del vídeo para esta estimación.
- La estimación rápida de audio prioriza M4A de 128 kbps. El MP3 de 320 kbps necesita una pista de audio y una duración. Su tamaño teórico equivale a 40 bytes por milisegundo, antes de etiquetas y cabeceras.
- El tamaño de un vídeo que ya contiene audio se cuenta una sola vez. Para pistas separadas se suman ambos tamaños, usando una pista compatible con el contenedor y la preferencia del selector. Si falta ese dato se omite la resolución. Las tasas, alturas, duraciones y tamaños se acotan antes de operar.
- Una pista de otro códec, un doblaje, la conversión y los cambios de disponibilidad pueden producir tamaños finales distintos. El selector sustituye las estimaciones al recibir los formatos reales.

### Mediciones aisladas

En PC se leyó una vez cada página pública usando las cabeceras ordinarias y sin sesiones. En la primera comprobación ambos vídeos devolvieron estado `OK`, sin URL de medios, HLS, DASH ni indicación de DRM. La tabla contenía descriptores y una dirección de transporte opaco que el lector no utiliza. En una segunda ejecución se midió desde el inicio de la consulta de HTML hasta la vista previa, con los siguientes resultados.

| Página pública | Descriptores iniciales | Tiempo hasta la vista previa | Audio rápido | MP3 320 | Vídeo 360p | Vídeo 720p |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| [Big Buck Bunny de 635 s](https://www.youtube.com/watch?v=aqz-KE-bpKQ) | 40 | 1,883 s | 10 271 974 B | 25 400 000 B | 30 116 208 B | 170 253 731 B |
| [Big Buck Bunny de 597 s](https://www.youtube.com/watch?v=YE7VzlLtp-4) | 33 | 0,704 s | 9 655 429 B | 23 880 000 B | 25 365 131 B | 84 680 110 B |

Ambas consultas devolvieron `null` como resultado reproducible. Los tiempos y tamaños son observaciones puntuales del equipo y la red de prueba. En el [Short del catálogo](https://www.youtube.com/shorts/cA0oLmJiEZA), una de las 31 entradas sí anunciaba una URL MP4 directa. Una solicitud de los primeros 32 bytes recibió HTTP 403 y la comprobación se detuvo. No se guardaron páginas ni direcciones temporales.

Una segunda prueba local utilizó el caso `watch` de `NativeYouTubeDocumentSamples` con 40 descriptores sin URL y 2 320 747 caracteres. En la misma configuración de JVM de la tabla anterior se alternaron 51 pares tras 18 calentamientos. Ambas rutas devolvieron el mismo resultado de reproducción vacío. El análisis de la ficha y los relacionados antes de descartar la oferta tardó 16,12 ms de mediana y asignó 11,62 MB por lectura. La salida temprana con la nueva vista previa tardó 8,02 ms y asignó 6,45 MB, con menor tiempo en los 51 pares. La prueba excluye la red y los tiempos del proveedor de compatibilidad.

### Caché y reproducción

Se compararon `premium/extractor/BaseVideoUrlExtractor.java` (56–57, 174–181 y 343–350), `premium/shorts/preload/ShortsPreloadHelper.java` (49 y 74–129), `ShortsPreloadHelper$doPreload$2.java` y `exoplayer/preload/PreloadFormat.java` bajo `snaptube-analysis/jadx/sources/com/snaptube/`. La referencia agrupa solicitudes por vídeo, cancela las que dejan de ser útiles y distingue los datos de audio y vídeo en memoria. En SnapSeal las peticiones iguales se comparten y se conserva como máximo un Short siguiente sobre Wi-Fi sin límite de datos. Cambiar idioma, compatibilidad o modo restringido invalida las ofertas ya consultadas y la precarga. `PlaybackQualitySelectDialog.java` y `p396o/iu8.java` separan la preferencia de calidad de reproducción del selector de descarga. SnapSeal sigue ese comportamiento en `PlayerQuality.kt`.

## Formatos en dos etapas

`Engine.inspectWithPreview` mantiene la lectura en Kotlin como primer paso. Cuando una ficha pública normal no aporta un conjunto suficiente y el usuario tiene el adaptador activo, se puede pedir a ese componente su lista sin iniciar intérpretes JavaScript. `singleProgressivePage` admite una página de reproducción, un Short o una ficha individual de Music y sus alias públicos equivalentes. Se comprueba que el proveedor sea YouTube y que el identificador coincida con la ficha solicitada y con la página devuelta si se indica. Una respuesta con varias entradas queda excluida. Las listas, directos y parámetros contextuales conservan su recorrido. Una elección de idioma o subtítulos requiere la lista completa. Al recordar solo la calidad se utiliza la lista breve si contiene la etiqueta exacta de la fila elegida. También se comprueba esta condición al leer una tabla de memoria o recibir el resultado de otra solicitud en curso. Si falta la fila se solicita la lista completa. Las mediciones con 720p distinguen la primera inspección de las repeticiones.

Los enlaces individuales de Music y Shorts pueden reutilizar su propia inspección con las marcas de uso compartido `si` y `feature=share` o `feature=shared`. Se conserva el enlace original para la selección. Una lista, una posición temporal, una consulta ambigua o un fragmento impiden agrupar esas solicitudes. Un Short, una canción y la página normal del mismo identificador tienen entradas independientes.

En la ronda 400 se abrió una vez cada muestra con una instancia nueva del motor compatible en Android. En las tres el adaptador proporcionó una tabla breve. Se comprobó que cada opción tenía un plan Kotlin y que el alias devolvía las mismas fuentes sin otra consulta. Los tiempos corresponden a las tres muestras concretas.

| Enlace | Tiempo hasta la tabla | Opciones con conversiones | Repetición | Enlace compartido |
| --- | ---: | ---: | ---: | ---: |
| Vídeo | 4 212 ms | 30 | 7 ms | 2 ms |
| Music | 2 650 ms | 25 | 3 ms | 2 ms |
| Shorts | 2 321 ms | 27 | 3 ms | 1 ms |

En reproducción, Music entregó un fotograma de 1080 × 1080 y Shorts uno de 1080 × 1920, ambos con pista de audio. No se descargaron archivos de estas publicaciones. La prueba de `ResolutionPerformanceTest` se activa con `-e measureResolution true -e resolutionSurface music` o `shorts` en el paquete QA. Solo `watch` admite la comprobación opcional de cabecera de archivo.

`Media.publicWatchOffer` comprueba que hay audio original y al menos una opción audiovisual y que cada fila tiene un plan de transferencia válido con las herramientas instaladas. Una tabla incompleta pasa a la consulta habitual. La oferta inicial usa la clave `youtube-public`. Se guarda la elección en la tarea y se mantienen separadas las referencias en memoria. Si caduca, se vuelve a comprobar el acceso a la página y a identificar las pistas antes de escribir el archivo.

Al abrir **Más formatos**, `inspectMore` consulta la lista ampliada. Mientras llega se puede elegir una opción confirmada. Si el usuario vuelve atrás, se cancela la consulta de esa pantalla. Se conservan nombre, contenedor, calidad, pista y tipo de subtítulo cuando el nuevo resultado permite la misma selección. Si falta alguna parte se puede seguir usando la primera tabla o pasar explícitamente a la completa y volver a elegir. Cuando el servicio deniega el acceso se desactivan las dos pantallas. La cola resuelve una calidad solicitada antes de la respuesta y solo la acepta si hay coincidencia.

`YouTubeFormatsTest` y `FormatExpansionTest` comprueban ambos recorridos. Las [mediciones de Android](RENDIMIENTO.md) distinguen los tiempos de las dos consultas y la actualización del selector. Las estimaciones, los planes de transferencia y los bytes recibidos son comprobaciones diferentes.

## Subtítulos temporizados

`NativeTimedText.read(url, restricted)` solicita exactamente la pista elegida mediante HTTPS en `/api/timedtext`. No sigue redirecciones hacia otra URL ni cambia parámetros de acceso o formato. Una respuesta vacía produce `null`. La descarga y el análisis usan límites independientes y no se escriben ficheros temporales.

`NativeTimedText.supports(ext)` identifica `xml`, `srv1`, `srv2`, `srv3`, `ttml`, `srt` y `json3`. `NativeTimedText.toVtt(xml)` devuelve WebVTT de texto plano cuando existen intervalos válidos. El lector SAX distingue los segundos decimales del formato `transcript` y los milisegundos de `timedtext`. Mantiene saltos de línea y texto de segmentos, ordena las entradas, elimina duplicados idénticos y escapa el marcado. Para estos dos esquemas, cuando falta una duración, toma como final el siguiente instante de inicio distinto si existe. Se omite una entrada final sin duración conocida.

`NativeTtml` conserva los idiomas ofrecidos solo en TTML en la respuesta de YouTube. Si ya hay WebVTT para ese idioma, tiene preferencia. El lector admite tiempo de medios en paralelo, relojes, horas, minutos, segundos, milisegundos, fotogramas y pulsos. Combina los tiempos relativos con los límites de los elementos superiores y divide cada párrafo cuando cambia el texto visible de sus segmentos. Conserva los saltos `br` y elimina únicamente líneas iguales en el mismo intervalo. Los estilos visuales, las imágenes, las fuentes y los metadatos se omiten. Se rechazan los contenedores secuenciales y los relojes externos. Una línea sin límite temporal conocido queda fuera del resultado. La referencia local `exoplayer/caption/C5250e.java` confirma el tratamiento de líneas TTML duplicadas. La lectura y conversión de SnapSeal están implementadas en Kotlin con SAX.

`NativeSrt` y `NativeJson3` solo se activan con un único parámetro explícito `fmt=srt` o `fmt=json3`. SubRip admite índices opcionales, milisegundos con coma o punto y texto de varias líneas. JSON3 lee los segmentos `utf8` de cada evento en orden, mantiene las ventanas independientes para las ampliaciones `aAppend` y omite definiciones vacías. Si falta la duración usa el siguiente inicio distinto disponible. Las palabras de un evento comparten el mismo intervalo en la salida. No se conserva el resaltado individual de cada palabra. Los dos formatos conservan la prioridad de una pista WebVTT ya disponible.

La lectura rechaza declaraciones de entidades, DTD y la resolución externa. Los máximos son 2 000 000 de bytes de entrada, 3 000 000 de bytes de WebVTT, 12 000 entradas, 8 192 caracteres por entrada y siete días de tiempo. Los lectores de XML y JSON limitan el anidamiento a 24 niveles, el tamaño de la estructura a 120 000 elementos y los atributos o claves de cada elemento a 128. Cada párrafo TTML admite hasta 128 tramos con tiempos distintos. JSON3 rechaza claves duplicadas, números ambiguos y texto Unicode incompleto.

`NativeTimedTextTest`, `NativeTtmlTest` y `NativeTimedTextFormatsTest` usan metadatos y respuestas simuladas locales. Sus 25 pruebas pasaron en JVM aislada con la depuración de corrutinas activada y desactivada. Comprueban selección y prioridad de formatos, tiempos anidados, marcado, duplicados, límites, cancelación y modo restringido. Estas comprobaciones no necesitan consultar un vídeo real.

## Canales y listas

`NativeChannel.collection(url, from, count, language, restricted)` acepta una posición inicial desde 1 y tamaños de 1 a 250. Reconoce canales por identificador, alias y rutas públicas, incluidos los sufijos `videos`, `shorts`, `playlists` y `streams`. En ausencia de sufijo pide Vídeos. También acepta enlaces de listas de YouTube y Music. La descripción para Información procede de los metadatos del canal.

- Solo se lee la pestaña marcada como seleccionada cuando coincide con la que se solicitó. Una portada del canal que el servicio devuelva en lugar de Shorts queda excluida.
- Las tarjetas de una lista proceden de su propio bloque de pistas. El identificador de lista se contrasta con los datos disponibles de la cabecera y la acción de reproducción. Se excluyen anuncios, recomendaciones, filas privadas y elementos marcados como no reproducibles.
- El lector conserva la posición de los elementos públicos y solicita el siguiente bloque cuando hace falta. Admite tanto las filas antiguas como las tarjetas modernas y las dos representaciones del cursor. La respuesta debe estar dirigida a la misma sección.
- Para desplazarse sin volver a solicitar las páginas anteriores quedan hasta seis ventanas de continuación en memoria. Cada una conserva las tarjetas aún pendientes, el cursor y los datos de cabecera. Se reutiliza una sola vez en la siguiente posición exacta, durante tres minutos, con la misma URL, idioma y modo restringido. Volver a la primera página fuerza una consulta nueva.
- Los recuentos públicos pueden incluir elementos que YouTube oculta. `received` indica cuántas filas ha devuelto el lector. Al final puede ser inferior al tamaño solicitado.

## Comentarios

`NativeComment.comments(url, newest, count, language, restricted)` obtiene la sección de comentarios del ID solicitado. Parte del enlace público de reproducción y de la sección `comments-section`. El orden Más recientes requiere que el servicio ofrezca esa opción. Las filas se enlazan con sus datos por las claves de comentario y de estado de reacción. Solo se consideran las filas presentes en el hilo y las respuestas del bloque correspondiente. Las fechas relativas quedan sin marca temporal exacta.

La vista admite hasta 200 comentarios. Reserva una cuarta parte del límite para respuestas, con un máximo de cuatro por hilo y hasta seis solicitudes de respuestas en total. El tamaño final depende de la disponibilidad de hilos y respuestas. La ausencia de una sección válida, de la opción de orden solicitada o de comentarios públicos produce `null`. El lector se limita a la lectura.

El [panel de respuestas](REPRODUCTOR.md) abre un hilo concreto y conserva las respuestas de la primera consulta. Cuando el servicio ofrece una continuación, `CommentReplies` pide una página cada vez y muestra hasta 20 filas por pulsación. Solo se acepta el destino `comment-replies-item-` seguido del ID del comentario principal. El lector verifica los identificadores de los mensajes, evita duplicados y detiene una continuación vacía o repetida. El límite por hilo es de 200 respuestas y 20 consultas adicionales. La continuación no se escribe en disco y no se usa al cambiar de vídeo, idioma o política de contenido.

En el ensayo público de la ronda 215 aparecieron 30 comentarios principales. Uno de los hilos pasó de cuatro respuestas en la vista previa a 21 distintas en dos páginas. Las consultas y el análisis tardaron 2 702 ms en total. El informe solo recoge cantidades y tiempo. `NativeCommentTest` y `CommentRepliesTest` cubren destinos ajenos, cancelación, doble toque y denegaciones. En el dispositivo, `ReplySheetTest` también verifica que el desplazamiento de la lista anterior se conserva al cerrar el hilo.

## Transporte y comprobaciones

`NativeChannelWeb.kt` obtiene el HTML mediante `NativeWeb`. Las continuaciones se envían exclusivamente a las rutas públicas fijas de navegación y comentarios de YouTube. Se usan el cursor opaco de la sección, la versión del cliente publicada en la página y el idioma elegido. Las peticiones no incluyen cookies, claves, datos del visitante ni credenciales. Se aplica `YouTube-Restrict: Strict` tanto al HTML como a las continuaciones cuando está activado el modo restringido. Los errores HTTP y las cancelaciones se propagan. Los cursores repetidos, destinos incorrectos y respuestas demasiado grandes se rechazan o detienen la paginación. No se guardan páginas, cursores ni datos de comentaristas en disco.

Las pruebas de JVM se pueden ejecutar desde la carpeta de la aplicación con el siguiente comando.

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "org.snapseal.nativeapp.NativeYouTube*Test" --tests "org.snapseal.nativeapp.NativeSearchTest" --tests "org.snapseal.nativeapp.NativeChannelTest" --tests "org.snapseal.nativeapp.NativeCommentTest" --tests "org.snapseal.nativeapp.NativeTimedTextTest"
```

La comprobación de esos nueve grupos, compilados contra la API 37 de Android y ejecutados con Kotlin/JVM y JUnit, pasó las 57 pruebas tanto con depuración de corrutinas y aserciones activadas como sin ellas. Incluyen fichas válidas y dañadas, fuentes directas y ausentes, DRM, subtítulos, capítulos, enlaces, cabeceras, selección de pestaña, paginación, orden de comentarios, respuestas de otros hilos, cancelación y restricciones HTTP.

La comprobación de red se hizo en PC con la página pública de [Big Buck Bunny](https://www.youtube.com/watch?v=YE7VzlLtp-4). Los resultados dependen del momento y del acceso del visitante.

| Consulta | Resultado observado |
| --- | --- |
| Ficha | Duración de 597 segundos, tres pistas de texto y 20 relacionados. La página no ofreció ninguna fuente directa ni un manifiesto HLS. No se pudo verificar reproducción ni descarga de ese vídeo con este lector. |
| Texto temporizado | Las tres solicitudes a las URL originales devolvieron HTTP 200 con el cuerpo vacío. Pudo verificarse el anuncio de las pistas y su tratamiento como no disponibles, pero la conversión se comprobó con XML sintético. |
| Music y Shorts | Music devolvió título y portada del vídeo principal sin fuentes reproducibles. La ficha del primer Short del canal ofreció una fuente directa MP4 de 17 segundos con identificador de formato 18. No se descargó el archivo. |
| Canal | Se obtuvieron 32 tarjetas con portada en cada una de las cuatro pestañas solicitadas. |
| Lista pública del canal | En español se leyeron 106 posiciones, cruzando el límite de 100 de la primera respuesta. En portugués se recuperaron las 320 posiciones con una petición inicial y tres continuaciones, en grupos de 50, 150 y 120. Se contrastaron los 320 índices y el identificador de lista del servicio. Las 318 URL distintas incluyen dos vídeos presentes dos veces en el listado original. |
| Destacados y Más recientes | Con un límite de 40 se obtuvieron respectivamente 30 hilos y 10 respuestas, y 30 hilos y 4 respuestas. Todas las respuestas correspondían a un hilo presente. |

El ensayo de red solo registró recuentos y comprobaciones de estructura. Estas pruebas unitarias no necesitan conexión ni contienen respuestas reales del servicio.
