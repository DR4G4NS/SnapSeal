# Comprobación de los sitios en Android y en el PC

El catálogo actual consta de **42 accesos web directos**, 45 fichas de entrada manual e historial y una carpeta local para los estados de WhatsApp. Las rondas siguientes corresponden a distintas etapas de desarrollo. Una ficha, una respuesta de portada, el primer fotograma, un fragmento válido y un archivo entero son resultados distintos.

## Resultados de SnapSeal 0.3 en el teléfono

En las rondas 332 a 457 se usó el 21121210G con Android 17, ARM64 y Wi-Fi. Se abrió cada uno de los 42 accesos desde la barra del navegador. Apareció contenido en 39 y un control de acceso en tres. Ninguno quedó en el error de conexión del navegador. Una cuenta, una red o una publicación distinta pueden cambiar el resultado.

- **Publicación** indica lo observado en el navegador y el selector, con muestras independientes para [X](MOTOR_X.md) y [música](MOTOR_FICHAS.md). Las pruebas de lectura permitieron detectar los rechazos de 4shared y MThai. Se retiraron las ofertas que no superaban la comprobación.
- **Reproducción** indica que el reproductor con compatibilidad avanzó y, si había imagen, entregó un fotograma. Se reprodujeron 21 de las 22 publicaciones seleccionadas y otra versión autorizada de la canción de Palco MP3. Las dos pruebas posteriores con Music y Shorts elevaron a 24 el número de entradas con reproducción nativa verificada en la edición con compatibilidad. Otras dos [pruebas de avances de Deezer](MOTOR_FICHAS.md#avances-de-deezer-en-android-17) llevaron el total a 25 entradas, incluidos los fragmentos promocionales. El reproductor de la propia página se probó aparte y con el sonido desactivado. En Youku el resultado corresponde a la web.
- **Archivo verificado** identifica un archivo de prueba en almacenamiento temporal. Hay 18 entradas verificadas con lectores Kotlin y también X, Palco MP3 e Internet Archive. En YouTube, Music y Shorts se usó el adaptador para obtener formatos y el transporte propio para generar los archivos. En total son 24 entradas del directorio con alguna muestra verificada. Se incluyen avances y promocionales cuando eso era lo ofrecido. Una raya indica que no se ha confirmado esa etapa. No se añadieron esos archivos a la biblioteca personal.
- Las columnas pueden usar publicaciones, reproductores y calidades diferentes. Por ejemplo, en X se reprodujo SpaceX y se comprobó un archivo de NASA. En Internet Archive se reprodujo una charla y se probaron por separado dos grabaciones del catálogo. Las fichas que redirigen se distinguen del archivo elegido por el motor. Las dimensiones de la reproducción no indican la calidad guardada.

| Acceso | Portada | Publicación y acción | Reproducción | Archivo verificado |
| --- | --- | --- | --- | --- |
| Instagram | Contenido | Calidades | 640 × 640 sin audio | MP4 sin audio |
| Facebook | Control de acceso | Redirección en la página. Enlace resuelto por el lector | 400 × 224 + audio | MP4 con audio |
| TikTok | Contenido | El reproductor web indicó protección | — | — |
| YouTube | Contenido | El reproductor web indicó protección. El enlace compartido de la muestra CC ofreció pistas HLS | 1920 × 1080 + audio | MP4 de 596 s con audio¹ |
| Vimeo | Contenido | Reproductor oficial. La prueba de archivo quedó sin confirmar | — | — |
| SoundCloud | Contenido | Acceso limitado. Búsqueda y segunda página verificadas | — | — |
| Dailymotion | Contenido | Calidades | 1280 × 720 + audio | HLS con audio |
| X | Contenido | Flecha y calidades en publicaciones y visor | 1920 × 1080 + audio | MP4 de NASA con audio |
| Instagram Reels | Contenido | Calidades | 472 × 840 sin audio | Vídeo sin audio |
| YouTube Music | Contenido | Reproductor web con protección. Enlace con 25 opciones | 1080 × 1080 + audio | Audio de 176 s |
| YouTube Shorts | Contenido | Reproductor web con protección. Enlace con 27 opciones | 1080 × 1920 + audio | Vídeo con audio de 25 s |
| Threads | Contenido | Calidades | 720 × 1280 + audio | Vídeo con audio |
| Kwai | Contenido | Calidades | 720 × 1280 + audio | Vídeo con audio |
| SnackVideo | Contenido | Calidades | 576 × 1024 + audio | Vídeo con audio |
| Snapchat | Contenido | Calidades | 540 × 960 + audio | Vídeo con audio |
| Bluesky | Contenido | Calidades desde el enlace permanente | 1280 × 720 + audio | HLS con audio |
| Reddit | Contenido | Ruta no apta para extracción pública | — | — |
| Pinterest | Contenido | Calidades | 480 × 852 + audio | HLS con audio |
| VK | Contenido | Acceso limitado | — | — |
| Odnoklassniki | Control de acceso | Acceso limitado | — | — |
| Palco MP3 | Contenido | El primer enlace redirigió. Otra versión autorizada sí funcionó | Audio, otra versión | MP3 de 159 s |
| Anghami | Contenido | Ficha o reproductor oficial. Dos consultas del lector sin datos | — | — |
| Vevo | Contenido | Calidades en el vídeo de presentación del portal | 1920 × 926 + audio | MP4 de presentación |
| Google Drive | Contenido | Acceso limitado | — | — |
| 4shared | Control de acceso | HTTP 403 al comprobar el archivo | — | — |
| Funny or Die | Contenido | Calidades del vídeo de presentación | 1280 × 720 sin audio | Promocional de 27,7 s sin audio |
| Youku | Contenido | Redirección. Reproductor oficial en el enlace internacional | Web 864 × 424 | — |
| Metatube | Contenido | Calidades | 720 × 1280 + audio | Vídeo con audio |
| iQIYI | Contenido | Reproductor oficial internacional. El navegador rechazó el inicio automático | — | — |
| Tudou | Contenido | Redirección fuera del sitio | — | — |
| ICC Cricket | Contenido | Calidades | 1920 × 1080 + audio | Pistas separadas con audio |
| Bola | Contenido | Reproductor oficial | — | — |
| MThai | Contenido | HTTP 403 al comprobar el archivo | — | — |
| Twitch | Contenido | Reproductor oficial | — | — |
| Bandcamp | Contenido | Calidades | Audio | Pista de 260,9 s |
| Internet Archive | Contenido | Calidades. Otras obras de NASA y LibriVox para la transferencia | 320 × 240 + audio | MP3, M4B y MP4 silencioso |
| TED | Contenido | Calidades | 1920 × 1080 + audio | Pistas separadas con audio |
| PeerTube | Contenido | Calidades | 1920 × 1080 + audio | MP4 con audio |
| Mixcloud | Contenido | Solo se ofreció una vista previa | Audio | Avance de audio de 21 s |
| Shazam | Contenido | Ficha de música | — | — |
| Deezer | Contenido | Ficha de música y avances en dos canciones | Dos fragmentos de 29,99 s | — |
| Spotify | Contenido | Ficha en la web. El lector indicó acceso restringido | — | — |

¹ La muestra de YouTube fue un vídeo público de Blender. La página del navegador marcó su reproductor como protegido y la acción se detuvo allí. En la prueba de resolución del enlace en Android, el adaptador ofreció una pareja de pistas HLS sin cifrado. El motor Kotlin transfirió ambas y las unió localmente. MediaExtractor reconoció AVC y AAC de 596 s. No se leyó el contenido de un reproductor protegido.

En la ronda 400, los enlaces públicos individuales de YouTube Music y Shorts ofrecieron formatos en 2 650 y 2 321 ms, respectivamente. En las dos consultas el adaptador obtuvo la tabla y Kotlin construyó los planes para cada opción. Se comprobó imagen y audio sin guardar archivos. La prueba se hizo con enlaces independientes del reproductor web.

### Qué se comprobó en los archivos

`PublicRoundTripTest` comprueba las pistas de cada archivo, recorre las muestras y compara la última marca de tiempo con la duración declarada y, si existe, con la de la publicación. El límite habitual son 12 MiB por caso. Las pruebas ampliadas de Kwai, ICC Cricket y TED admitieron hasta 40 MiB por caso. Las primeras respuestas de PeerTube fallaron con 502. Una consulta posterior entregó la grabación verificable. En los MP4 fragmentados se corrigió el índice para que la duración de un fragmento no aparezca como duración de la película. El control de pistas sociales incluyó las variantes sin audio de Instagram y Reels.

En las rondas 378 y 383, `saved_bytes` mide la cantidad confirmada al pausar y `reused_bytes` la que el motor aceptó al continuar. El tamaño de los archivos temporales incluye índices y espacio reservado. Las primeras rondas de este ensayo carecen de esos contadores. El valor `fresh_reader=1` indica que se construyó otro motor, sin la selección en memoria.

| Muestra | Pausa confirmada | Reutilizados | Condición |
| --- | ---: | ---: | --- |
| Pinterest | 216 576 B | 216 576 B | Otro motor y mismo motor |
| Snapchat | 23 874 B | 23 874 B | Otro motor |
| PeerTube | 56 857 B | 56 857 B | Otro motor |
| Dailymotion | 154 536 B | 0 B | Otro motor. Cambiaron las rutas de los fragmentos |
| Dailymotion | 154 536 B | 154 536 B | Misma tarea y mismo motor durante la vigencia de la selección |

Se compararon las listas HLS sin guardar direcciones. En Dailymotion cambiaron las rutas a pesar de coincidir el número de fragmentos, las duraciones y los intervalos. La reanudación sigue exigiendo la misma lista. La memoria de una tarea pública puede conservar la selección hasta su caducidad original. Otras tareas, cambios de formato, cambios de política y las descargas privadas quedan fuera de esta recuperación rápida.

### Catálogo manual y funciones de descubrimiento

Las cabeceras de 36 portadas cubren 24 referencias de vídeo y música y los [12 accesos manuales para adultos](MOTOR_18.md). Entre las 24 hubo seis respuestas 200, seis redirecciones, siete dominios sin resolución, cuatro esperas agotadas y una portada sin respuesta clasificable. Entre las doce hubo diez respuestas 200 y dos redirecciones. Las solicitudes no siguieron las redirecciones. No se abrieron publicaciones para adultos. Las otras nueve fichas históricas o de acortadores se mantienen para información.

Se verificaron búsqueda con filtros, Shorts, SoundCloud, 45 tarjetas de música y 14 respuestas públicas en dos páginas. Se guardaron recuentos y tiempos sin copiar comentarios, identificadores o contenidos de cuentas.

En la ronda 393, el lector de fichas encontró artista y duración en Shazam y Deezer. Ninguna de las dos fichas ofreció un avance de audio. Spotify indicó acceso restringido. Las muestras de vídeo y episodio de Anghami no entregaron metadatos suficientes para asociar un archivo. Estas consultas no solicitaron cuerpos de audio.

### Shorts, YouTube Music, SoundCloud y Deezer

En las rondas 433–440 se consultó cada publicación una vez. Se registraron la respuesta del proveedor, el tiempo de resolución y las pistas del archivo cuando lo hubo. El presupuesto de cada archivo temporal se fijó en 12 MiB. No se añadieron a la cola ni a la biblioteca. El contenido de las muestras no se distribuye con SnapSeal.

- **Music.** Para [Titan](https://music.youtube.com/watch?v=0ROtjHmY6-M), de Scott Buckley, el adaptador devolvió 25 opciones en 2 575 ms. El lector HLS de Kotlin guardó 1 070 831 bytes de audio en 2 184 ms. Android encontró la última muestra a los 175 682 ms y una duración declarada de 175 728 ms. El [autor](https://www.scottbuckley.com.au/library/titan/) publica la obra con licencia [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
- **Shorts.** La [primera muestra de cocina](https://commons.wikimedia.org/wiki/Special:PermanentLink/875668371), de Vitaly Zdanevich, quedó sin localizar en YouTube. Para el [Short de entrevista](https://www.youtube.com/shorts/8hVPLYEIlD8) de YMHStudios se obtuvieron 30 opciones en 4 260 ms. La prueba eligió dos pistas y las unió en el teléfono en 1 457 ms. Android leyó vídeo y audio, 251 899 bytes, con última muestra a 25 216 ms y duración de 25 263 ms. La [revisión de la fuente en Commons](https://commons.wikimedia.org/wiki/File:Jessica_Kirson1.png) identifica la publicación original y la licencia [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).
- **SoundCloud y Deezer.** Se usaron las direcciones de la [misma grabación de Titan](https://musicbrainz.org/recording/00159caa-69fe-444e-b2ce-7ca408afac3a). SoundCloud indicó acceso restringido. En Deezer se confirmó la ficha con título y artista, sin avance disponible. Ninguno produjo un archivo en estas pruebas.

Los valores `0` de las columnas de pausa y reanudación de estas cuatro filas indican que no se interrumpió la transferencia. Las pruebas de reproducción de Music y Shorts de la ronda 400 usaron dos publicaciones diferentes.

## Histórico de 0.2 y rondas anteriores

| Entorno | Resultado | Qué permite concluir |
| --- | --- | --- |
| Android, 42 documentos de WebView | 38 acciones **Descargar** y cuatro **Ver ficha** | La aplicación presenta la acción asociada con cada publicación de prueba. El contenido era sintético y el navegador tenía la red bloqueada. |
| Android, artículos de prueba y rutas manuales de vídeo | 25 dominios de 24 fichas y 12 de la categoría 18+ | WebView local identificó la publicación, excluyó las vistas previas y se detuvo ante barreras de acceso. Los nueve acortadores o sitios históricos no formaron parte de este recorrido. |
| PC, 42 publicaciones públicas | 17 tablas de formatos, tres reproductores oficiales y una ficha de música | Se consultó cada enlace con el motor Kotlin, sin sesión, WebView ni adaptador. El resultado acredita una selección posible para al menos una pista en cada tabla. |
| PC, versiones alternativas | Dos reproductores oficiales y una restricción | Se identificaron las publicaciones internacionales de Youku e iQIYI. El lector se detuvo en Tudou. |
| PC, archivos públicos de MDN | MP4 de 1 128 375 bytes y WebM de 554 058 bytes | La página contenedora se simuló. Las cabeceras y los primeros bytes de cada archivo se comprobaron por HTTPS. Los tamaños proceden de la respuesta. |

En el informe de 42 publicaciones del PC, `TABLE` exige que el selector produzca un plan de transferencia para una opción nativa. Las columnas `videos` y `audio` cuentan opciones sin conversión. Un vídeo con sonido integrado puede tener cero opciones independientes de audio. `PLAYER` identifica una página oficial, `CARD` una ficha, `CONFIRMATION` una confirmación solicitada por Drive y `NO_MATCH` o `NO_CARD` la falta de datos verificables. Se registraron siete restricciones, una denegación en YouTube, dos HTTP 403 y un HTTP 406. Las demás filas fueron ocho sin coincidencia, una ficha sin identificar y la confirmación de Drive. El caso de X en el PC solo vio el documento inicial. En Android el lector también dispone del reproductor de WebView.

Las rondas de Internet del teléfono preceden a las últimas correcciones de interfaz. En una repetición posterior la red activa del móvil no pudo resolver el dominio de control. Las pruebas omitidas por ese motivo se separan de las que sí consiguieron consultar el sitio.

## Segunda ronda en Android 17 con el 21121210G

El 20 de diciembre se comprobó la extracción pública de SnapSeal 0.2.0 desde un segundo teléfono. La columna de resultado distingue la fuente, el primer fragmento y la verificación de las pistas locales.

| Recorrido | Alcance | Resultado |
| --- | --- | --- |
| Portadas, ronda 215 | 42 enlaces directos, WebView con un perfil temporal | Abrieron 41 al primer intento. Palco MP3 alcanzó el límite de 18 s y se abrió al repetirlo por separado. Facebook, Odnoklassniki, TED y Mixcloud mostraron texto relacionado con el inicio de sesión. Internet Archive se reconoció por elementos visuales. |
| Entradas manuales y 18+ | Cabeceras HTTPS en el segundo dispositivo, ronda 241 | De 24 direcciones antiguas, seis HTTP 200, seis redirecciones, ocho fallos DNS, tres esperas agotadas y una respuesta no disponible. En las doce de adultos, diez HTTP 200 y dos 301. Sin seguir redirecciones ni leer cuerpos. |
| Kotlin, rondas 185 y 188 | 19 enlaces diferentes. Facebook se consultó en las dos rondas | 17 entregaron al menos 16 KiB con una cabecera multimedia reconocida. Facebook y Palco MP3 no dieron una oferta en estas consultas. |
| [Navegador de SnapSeal](SITIOS.md#detección-sesiones-y-límites) | 23 servicios en distintas rondas entre la 213 y la 249 | En 20 se detectó la publicación automáticamente y se pudo editar el nombre y elegir la descarga al menos una vez. SoundCloud y Odnoklassniki mostraron «Reintentar». En VK se detuvo el análisis. X se probó aparte. |
| [Palco MP3, segunda canción](MOTOR_MUSICA.md#segunda-canción-en-el-21121210g) | Fichas públicas del artista y la canción, ronda 236 | Kotlin enumeró 13 entradas del artista, localizó una sola coincidencia y verificó 74 960 bytes de MP3 con ID3. El primer enlace no conservaba la identidad de la canción. |
| [X, navegador y enlace compartido](MOTOR_X.md) | Dos publicaciones, una de ellas una grabación de una emisión | Formatos sin adaptador. MP4 de 33 s con audio y vídeo verificados después de una pausa. En la grabación se verificó un fragmento MPEG-TS. |
| [Instagram, Reels y Facebook](MOTOR_SOCIAL.md) | Páginas públicas y pruebas DASH independientes | En Facebook se obtuvo una opción al repetir el análisis de la página. La disponibilidad varió entre respuestas. El montaje con subtítulos se comprobó con datos sintéticos. |
| Reproducción, ronda 205 | 22 enlaces de la muestra en la edición con compatibilidad | 19 vídeos con fotogramas y avance, 17 de ellos con audio, y 3 pistas de música. En los dos vídeos sin audio se contrastaron las cabeceras y el dato de la página. |
| Directo HLS, ronda 209 | Emisión de demostración de Unified Streaming | Vídeo 1080p y audio. El motor y Media3 lo identificaron como directo. |
| [YouTube, muestra B](RENDIMIENTO.md) | Adaptador opcional para la oferta inicial y la lista ampliada | Ocho alturas, entre 144p y 2160p. La prueba separada de una pista entregó 16 384 bytes de WebM. |
| [HLS](MOTOR_HLS.md) y [DASH](MOTOR_DASH.md) | Muestras públicas de prueba de Angel One | Transferencias y comprobaciones de archivo, incluida una pista de audio en español y subtítulos en inglés en MP4. |

La selección de 19 enlaces es distinta a la de la ronda 144. No se deben sumar los aciertos de las dos rondas ni atribuir una tasa al directorio completo.

## Comprobaciones del motor 0.2.0

Las consultas de medios se hicieron en el Android con enlaces públicos de prueba. La compilación con compatibilidad intenta primero la ruta Kotlin. El otro paquete excluye el adaptador. No se introdujeron cuentas ni se solicitaron permisos de terceros.

| Ronda | Criterio | Resultado |
| --- | --- | --- |
| Compatibilidad, 113 | Cabecera multimedia y primer fragmento de las 31 muestras de transferencia seleccionadas | 26 de 31. VK y Odnoklassniki marcaron restricciones, Drive presentó una confirmación y 4shared y MThai devolvieron HTTP 403. |
| Kotlin, 118 | Mismo subconjunto de 31 muestras | 18 de 31. YouTube y Shorts devolvieron HTTP 403. En Bola y Twitch se identificó un reproductor sin descarga directa. Tampoco se confirmó transferencia desde SoundCloud, X, YouTube Music ni Palco MP3. Se mantuvieron los cinco límites de la fila anterior. |
| Kotlin, 144 | Al menos 16 KiB y cabecera reconocible, con contador de bytes reales | 18 de las 19 muestras elegidas para repetir. Solo falló Palco MP3. |
| Compatibilidad, 144 | Otras seis comprobaciones, incluida la repetición de Palco MP3 | Se leyó un fragmento de X, YouTube Music, Palco MP3, Bola y Twitch. SoundCloud señaló expresamente que la pista no admitía la operación y se detuvo. |
| Anghami, 150 | Ficha de un vídeo y de un episodio | La página pública no devolvió datos suficientes en ninguno. |
| [Música](MOTOR_FICHAS.md) | Tres accesos web añadidos tras las 39 entradas iniciales | Shazam y Deezer devolvieron artista y duración. Se reprodujeron dos avances de Deezer. Spotify presentó una restricción. Tidal se mantiene en entrada manual. |
| Dominios para adultos | Una petición de cabecera por dominio desde el móvil | Diez respuestas 200 y dos 301. No se siguieron las redirecciones ni se bajaron imágenes, vídeos ni cuerpos de página. Las doce rutas se probaron con [datos sintéticos](MOTOR_18.md). |

En la muestra pública de YouTube [Big Buck Bunny](https://www.youtube.com/watch?v=YE7VzlLtp-4), la ronda 91 obtuvo el catálogo del adaptador opcional y descargó con Kotlin dos pistas HLS y texto en inglés. El archivo temporal de 7 571 675 bytes contenía H.264, AAC y texto. MediaExtractor midió 596 segundos de vídeo y audio. Al repetir el caso en la ronda 123 llegaron bytes de la primera pista y un segmento posterior devolvió HTTP 401. Se detuvo la operación. Un éxito previo no permite garantizar que el proveedor vuelva a entregar el medio.

La tabla inicial que sigue describe pruebas históricas de navegación y reproducción con los extractores disponibles en cada etapa. Esos resultados no son una medida de descargas completas en Kotlin. La tabla de transferencia que cierra el documento también incluye comprobaciones de escritorio.

## Primera ronda de navegación y reproducción

Entre el 18 y el 19 de diciembre de 2026 se abrió en un teléfono Android con Android 17 una portada y una publicación pública por cada uno de los **39 accesos web directos**. El selector ofreció formatos en **31** muestras. Por el enlace original se reprodujeron **30** muestras y, desde el medio visible en la página de Snapchat, otra más. En total, Media3 reprodujo **31 de 39** publicaciones, 27 vídeos y 4 pistas de audio. En 2 de los vídeos no se seleccionó audio.

Otra publicación, la de TikTok, avanzó en el reproductor del sitio web. Al sumar las dos formas de reproducción se comprobaron **32 de 39** muestras distintas. La vía web de TikTok no proporcionó un archivo para guardar. En una [segunda ronda](#prueba-con-una-segunda-publicación) se reprodujo vídeo en la web internacional de Youku. Sumando ambas rondas se observó reproducción en **33 de los 39 sitios**, 31 en Media3 y dos solo en WebView.

El catálogo cuenta por separado YouTube, Music y Shorts, y también Instagram y Reels. [Las muestras](../app/src/androidTest/assets/public_media.json) están en la aplicación de pruebas. El [inventario de sitios](SITIOS.md) recoge los alias y las comprobaciones independientes en el PC. Las [45 fichas por enlace](ENLACES.md) se probaron aparte.

## Qué se midió

- **Portada y ficha.** Se abrió cada enlace en WebView con un perfil temporal, sin sesión, con JavaScript habilitado y las imágenes de red bloqueadas. «Acceso visible» significa que se detectó texto de identificación. Puede estar presente incluso cuando el vídeo es público. «Vista gráfica» indica que se detectó contenido visual con poco texto.
- **V / A.** Número de opciones de vídeo y de audio que presentó el motor en ese momento. Incluye opciones de conversión. No es un recuento de pistas independientes.
- **Primera respuesta.** Se leyeron hasta 1024 bytes del recurso multimedia o del manifiesto de la fuente elegida. Un 403 indica que el servidor rechazó esa solicitud.
- **Reproducción nativa.** Se ejecutó una segunda resolución con Media3, sin volumen ni historial, y se exigió un avance de al menos 200 ms. En vídeo se exigió también el primer fotograma en pantalla. Se indica la resolución observada, que puede ser inferior a la máxima. «Sin audio» describe la pista seleccionada durante la prueba.
- **Reproductor del sitio.** Para las ocho muestras que no avanzaron en Media3 se abrió la misma publicación en un perfil efímero de Android WebView. Se exigieron dimensiones, fotogramas decodificados y al menos 350 ms de avance. Solo se aceptó una redirección móvil al mismo identificador. El audio de WebView se silenció de forma local. La muestra de control, un MP4 de MDN, se reprodujo a 960×540. Se eliminaron los perfiles de prueba al terminar.
- Las cifras recogen el último resultado de cada muestra tras corregir errores y volver a probar los casos afectados. No se intentó iniciar sesión, superar verificaciones ni retirar protecciones de contenido.

| Sitio | Portada | Ficha | V / A | Primera respuesta | Reproducción |
| --- | --- | --- | ---: | --- | --- |
| Instagram | Contenido | Contenido | 2 / 0 | MP4 | 640×640 sin audio |
| Facebook | Acceso visible | Contenido | 5 / 2 | video | 400×224 y audio |
| TikTok | Contenido | Contenido | 4 / 1 | HTTP 403 | Solo web · 576×1024 |
| YouTube | Contenido | Contenido | 12 / 4 | MP4 | 640×360 y audio |
| Vimeo | Contenido | Contenido | Pide verificación | — | Sin reproducir |
| SoundCloud | Contenido | Contenido | 0 / 2 | HLS | Audio |
| Dailymotion | Contenido | Contenido | 4 / 1 | HLS | 1920×1080 y audio |
| X | Contenido | Contenido | 4 / 1 | HLS | 1920×1080 y audio |
| Instagram Reels | Contenido | Contenido | 3 / 0 | MP4 | 472×840 sin audio |
| YouTube Music | Contenido | Contenido | 12 / 4 | MP4 | 360×360 y audio |
| YouTube Shorts | Contenido | Contenido | 12 / 4 | MP4 | 360×640 y audio |
| Threads | Contenido | Contenido | 1 / 1 | video | 720×1280 y audio |
| Kwai | Contenido | Contenido | 1 / 1 | MP4 | 720×1280 y audio |
| SnackVideo | Contenido | Contenido | 1 / 1 | MP4 | 576×1024 y audio |
| Snapchat | Contenido | Contenido | Acceso limitado | — | 540×960 y audio desde la web |
| Bluesky | Contenido | Contenido | 3 / 1 | MP4 | 1920×1080 y audio |
| Reddit | Contenido | Contenido | Pide verificación | — | Sin reproducir |
| Pinterest | Contenido | Contenido | 6 / 1 | HLS | 480×852 y audio |
| VK | Contenido | Contenido | 4 / 4 | MP4 | 490×360 y audio |
| Odnoklassniki | Acceso visible | Contenido | 5 / 1 | HLS | 852×478 y audio |
| Palco MP3 | Contenido | Contenido | 0 / 1 | MP3 | Audio |
| Anghami | Contenido | Contenido | Sin formatos | — | Sin reproducir |
| Vevo | Contenido | Contenido | 1 / 1 | MP4 | 1920×926 y audio |
| Google Drive | Contenido | Contenido | 5 / 2 | MP4 | 1920×1078 y audio |
| 4shared | Contenido | Contenido | 5 / 4 | MP4 | 640×360 y audio |
| Funny or Die | Contenido | Contenido | Acceso limitado | — | Sin reproducir |
| Youku | Contenido | Contenido | Sin formatos | — | Sin reproducir |
| Metatube | Contenido | Contenido | 1 / 1 | MP4 | 720×1280 y audio |
| iQIYI | Contenido | Contenido | Sin formatos | — | Sin reproducir |
| Tudou | Contenido | Contenido | Sin formatos | — | Sin reproducir |
| ICC Cricket | Contenido | Contenido | 6 / 2 | HLS+HLS | 1920×1080 y audio |
| Bola | Contenido | Contenido | 3 / 1 | HLS | 1280×720 y audio |
| MThai | Contenido | Contenido | 12 / 4 | MP4 | 640×360 y audio |
| Twitch | Contenido | Contenido | 4 / 2 | HLS | 1280×720 y audio |
| Bandcamp | Contenido | Contenido | 0 / 1 | MP3 | Audio |
| Internet Archive | Vista gráfica | Contenido | 2 / 1 | OGG | 320×240 y audio |
| TED | Acceso visible | Contenido | 8 / 2 | MP4 | 854×480 y audio |
| PeerTube | Contenido | Contenido | 5 / 1 | HLS | 1920×1080 y audio |
| Mixcloud | Acceso visible | Acceso visible | 0 / 3 | MP4 | Audio |

## Prueba con una segunda publicación

El 19 de diciembre se utilizaron [siete enlaces adicionales](../app/src/androidTest/assets/additional_media.json). Ninguno entregó formatos descargables. En las portadas internacionales se comprobó el acceso desde el menú al mantener pulsado el icono. [Youku](https://www.youku.tv/) mostró contenido. [iQIYI](https://www.iq.com/) mostró el acceso a la cuenta.

| Sitio | Muestra | Resultado adicional en el teléfono |
| --- | --- | --- |
| Vimeo | [Earth Spin Animation](https://vimeo.com/47358226) | Pidió verificación. La página sustituyó el elemento de vídeo. El reproductor oficial devolvió HTTP 403 en la repetición. |
| Reddit | [Descenso de Perseverance](https://www.reddit.com/r/space/comments/lpx9c7/perseverance_rovers_descent_and_touchdown_on_mars/) | Pidió verificación. No se pudo identificar un solo vídeo visible. |
| Anghami | [Apollo 13](https://play.anghami.com/episode/94161992) | Sin formatos. No se identificó un control de audio público en el episodio. |
| Funny or Die | [Tell Me When](https://funnyordie.com/2018/01/30/tell-me-when-a-comedic-short/) | Acceso limitado desde el extractor. El teléfono recibió HTTP 404 al abrir el artículo. |
| Youku | [Tráiler de Rey de las bestias](https://www.youku.tv/v/v_show/id_XNjM2NjY1MDM5Mg%3D%3D.html) | Vídeo en la web internacional, **864 × 424** en dos ejecuciones. Sin formatos descargables. |
| iQIYI | [Tráiler oficial de The Earth](https://www.iq.com/short/the-earth-4-elements-2b93ub90lsk) | La portada y la ficha mostraron acceso a la cuenta. El reproductor rechazó el inicio. |
| Tudou | [Tutorial de edición de vídeo](https://play.tudou.com/v_show/id_XNTIwNDY0MjkwOA%3D%3D.html?showid=dfada0047cd146c1b66a) | El reproductor mostró una restricción. |

En la muestra internacional de Youku se midieron fotogramas y avance del tiempo en un único reproductor visible. Esa medición no determina la identidad de cada fotograma ni comprueba la duración completa del vídeo. Al probar Vimeo se permitió que la misma página reemplazara una vez su elemento de vídeo. Los otros servicios conservaron los controles de acceso de sus sitios. No se importaron cookies ni cuentas.

## Interpretación y límites

- TikTok ofreció formatos para dos publicaciones, incluida una de su cuenta oficial. La entrega devolvió HTTP 403 incluso con las variantes de la muestra oficial. En su web sí se reprodujo el vídeo de esa cuenta a 576×1024. Vimeo y Reddit pidieron sesión o verificación. El enlace principal de Snapchat y el de Funny or Die limitaron el acceso.
- En Snapchat se verificó la URL canónica de la misma publicación de NASA y se seleccionó el medio público que aparecía en el navegador de SnapSeal. Al reproducirlo con Media3 se observó vídeo de 540×960 con audio. Las columnas de formatos y primera respuesta corresponden al enlace original.
- También se probó el reproductor insertado que declaraba la página de Vimeo para ese mismo identificador. Falló al entregar un bloque al decodificador seguro. No se atribuyó el error a un motivo que el dispositivo no confirmó.
- Anghami, Youku, iQIYI y Tudou no entregaron formatos reproducibles para los enlaces elegidos. Sus páginas web se pueden abrir. La causa concreta en el teléfono no se deduce de una respuesta genérica del extractor.
- En las primeras comprobaciones web, las páginas chinas de Youku y Tudou mostraron una restricción. En el reproductor de Anghami no avanzó el tiempo. En Vimeo, Reddit, Funny or Die e iQIYI no se validó un vídeo único y visible. Un resultado negativo solo describe la muestra y la sesión de prueba.
- Los resultados de VK, 4shared y MThai proceden de vídeos de YouTube insertados o enlazados. Bola sirvió el vídeo de Vidio. El ejemplo de Vevo es una demostración pública de su web. Las pruebas de estos enlaces no cubren los catálogos privados ni la totalidad del contenido alojado en cada plataforma.
- En la primera prueba de portada de Dailymotion la página quedó en blanco. La repetición mostró contenido. Las pruebas de Threads y Palco MP3 se repitieron después de ajustar la identificación de la publicación y el audio respectivamente. En ICC Cricket se volvió a comprobar la selección conjunta del vídeo y el audio HLS tras corregir una variante sin códec declarado.
- Este recorrido no guarda una copia de cada publicación ni prueba la descarga íntegra del catálogo. Las descargas completas, la combinación de vídeo y audio, los subtítulos y la reanudación se comprueban aparte con material permitido en Pruebas.
- Los estados de WhatsApp se leen de una carpeta elegida por el usuario. Se verificaron con documentos de prueba, fuera del catálogo de 39 accesos web.

## Prueba inicial de transferencia por sitio

Se comprobó la escritura de datos multimedia en 31 sitios. Estas comprobaciones son independientes del recuento de reproducción. En el teléfono, `DownloadProbeTest` eligió un formato de cada muestra, esperó a recibir datos y comprobó la firma del archivo temporal antes de retirarlo. La conexión ADB se interrumpió después de recuperar 18 resultados. Las otras 12 muestras de la tabla se comprobaron en el PC con la misma versión fijada del extractor, la selección de formato de Kotlin y la opción de prueba de yt-dlp. Para HLS el volumen de datos depende del primer segmento. Metatube requirió la detección HTML de `PageMedia`.

Cada fila confirma el comienzo de una transferencia. En las tres filas marcadas como pista de vídeo la fuente ofrecía el audio por separado. La cantidad indicada es el tamaño del fragmento inspeccionado. Una firma reconocible al principio de un archivo no acredita la integridad del archivo final.

| Sitio | Entorno | Contenido | Firma | Bytes de muestra |
| --- | --- | --- | --- | ---: |
| Instagram | Teléfono | Vídeo | MP4 | 39 880 |
| Facebook | Teléfono | Vídeo | MP4 | 130 048 |
| YouTube | Teléfono | Vídeo | MP4 | 64 512 |
| SoundCloud | Teléfono | Audio | MP4 | 31 744 |
| Dailymotion | Teléfono | Vídeo | TS | 31 744 |
| X | Teléfono | Vídeo | TS | 31 744 |
| Instagram Reels | Teléfono | Vídeo | MP4 | 64 512 |
| YouTube Music | Teléfono | Vídeo | MP4 | 64 512 |
| YouTube Shorts | Teléfono | Vídeo | MP4 | 31 744 |
| Threads | Teléfono | Vídeo | MP4 | 31 744 |
| Kwai | Teléfono | Vídeo | MP4 | 31 744 |
| SnackVideo | Teléfono | Vídeo | MP4 | 64 512 |
| Bluesky | Teléfono | Vídeo | TS | 31 744 |
| Pinterest | Teléfono | Vídeo | TS | 31 744 |
| VK | Teléfono | Vídeo | MP4 | 31 744 |
| Odnoklassniki | Teléfono | Vídeo | MP4 | 31 744 |
| Palco MP3 | Teléfono | Audio | ID3 | 31 744 |
| Vevo | Teléfono | Vídeo | MP4 | 31 744 |
| Google Drive | PC | Vídeo | MP4 | 10 241 |
| 4shared | PC | Pista de vídeo | TS | 27 448 |
| ICC Cricket | PC | Pista de vídeo | TS | 148 144 |
| Bola | PC | Vídeo | MP4 | 1 373 |
| MThai | PC | Pista de vídeo | EBML | 10 241 |
| Twitch | PC | Vídeo | TS | 95 127 |
| Bandcamp | PC | Audio | ID3 | 10 241 |
| Internet Archive | PC | Vídeo | MP4 | 10 241 |
| TED | PC | Vídeo | MP4 | 10 241 |
| PeerTube | PC | Vídeo | MP4 | 1 331 |
| Mixcloud | PC | Audio | MP4 | 10 241 |
| Metatube | PC | Vídeo | MP4 | 10 241 |

**Snapchat** fue la muestra 31 de transferencia. En el PC se probó la resolución pública de la publicación de NASA después de verificar que coincidían el identificador, la dirección canónica y el vídeo del reproductor. Se obtuvieron ocho opciones. El cliente de Kotlin interrumpió la descarga a los 63 491 bytes, conservó el ETag y reanudó el mismo recurso. La primera actualización posterior marcó 63 973 bytes. El MP4 de 960 píxeles de alto alcanzó **7 038 893 bytes** y superó la verificación estructural. Se retiró la muestra temporal. La prueba de reproducción de la misma publicación en el teléfono se hizo desde la detección del navegador, antes de añadir este método al selector.
