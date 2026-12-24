# Lectores internacionales

Los lectores Kotlin de esta sección trabajan con el HTML público y los reproductores identificados por el editor. El resultado de una consulta distingue una pista autorizada, la página oficial de reproducción, una ficha incompleta y una denegación de acceso. Un enlace de reproducción permite abrir esa página. El selector de descarga requiere un archivo o un manifiesto que el motor pueda interpretar.

## Referencia y alcance

La [lista de sitios](../app/catalog/sites_catalog.json) conserva los nombres históricos. La referencia local `snaptube-apktool/assets/full_sites.json` incluye las entradas de Funny or Die, Youku, iQIYI, Tudou, ICC, MThai y Bola. En `snaptube-analysis/jadx/sources/p396o/m1c.java` se identificaron los nombres de Funny or Die, Youku, Tudou e iQIYI. En `com/snaptube/extractor/pluginlib/sites/resources/SiteInjectCode.java`, las reglas generales reconocen marcos y fuentes del documento. Las estructuras de los editores se contrastaron con las [muestras públicas](../app/src/androidTest/assets/public_media.json) y [las ediciones adicionales](../app/src/androidTest/assets/additional_media.json). Los lectores y los datos de prueba son implementaciones propias.

## Qué reconoce cada sitio

| Sitio | Cómo se asocia el vídeo con la publicación | Límite comprobado |
| --- | --- | --- |
| Funny or Die | El bloque de WordPress dentro del artículo de estudio puede declarar un único MP4 de avance. La ruta pública de WordPress tiene que incluir el nombre exacto de esa ficha y el sufijo `sizzle`. En proyectos con un único enlace a YouTube se cotejan el ID de la página, la cabecera y el vídeo. | Los fondos de la plantilla, los avances de otro proyecto y los bloques ambiguos quedan fuera. Un reproductor explícito tiene prioridad. Si el autor limita la reproducción a un fragmento, solo se ofrece la página con el recorte original. |
| MThai | El número del artículo debe coincidir con el bloque `post-…` de WordPress cuando existe. El lector admite el marco y el enlace que ocupa por sí solo un bloque de vídeo de un proveedor conocido. | Se omiten referencias de otras noticias, enlaces ordinarios, anuncios y texto ambiguo. El medio de la muestra lo sirve YouTube. |
| Bola y Vidio | Se comprueba el número de la noticia. Además del marco y `VideoObject`, una galería numerada puede identificar cada publicación por `video_id` y `video_url` dentro de `window.kmklabs.gtm`. La ficha `window.kmklabs.article` tiene que confirmar el artículo. | Cada entrada debe enlazar un vídeo público de Vidio con el mismo número. Las recomendaciones, el contenido promocional, las filas sin identidad y las posiciones ambiguas se descartan. La ficha de Vidio distingue entre archivo y reproductor. |
| Youku y Tudou | Se cotejan el ID de la ruta, `videoId`, `config.playerConfig.vid` y los datos del vídeo actual en `window.__INITIAL_DATA__`. Cuando existen dos copias de la ficha, deben coincidir. | Se mantienen la edición y el dominio elegidos. Los nombres de las calidades y los datos de episodios recomendados no aportan archivos. |
| iQIYI | En la edición internacional se asocia el ID de `query` con `curVideoInfo.qipuIdStr`, el enlace público y los campos de la segunda ficha si existe. El marco oficial de `em.iq.com` declara el episodio mediante `spaData.resInfo`. | La muestra de China mostró un elemento de vídeo sin una fuente visible, un enlace canónico ni una sola aparición del identificador de la ruta. Se omitió el código de ejecución del reproductor. |
| ICC Cricket | El enlace canónico y el `VideoObject` identifican el mismo partido. Se conserva la clave `json-N` usada por la cola y la dirección de reproducción que declaró el editor. Un vídeo HTML puede identificar la ficha con `data-video-slug`. | Los seis MP4 que aparecían en una lista secundaria de la muestra no intervienen en la selección. Se rechaza una redirección a otro partido. |

## Selección y límites

- `NativeEmbedAddress.kt` valida el dominio y la identidad antes de abrir el documento. Admite las dos representaciones del relleno de los identificadores de Youku y Tudou. El parámetro de idioma de iQIYI conserva el episodio entre `short` y `play`.
- `NativeInternationalState.kt` interpreta únicamente objetos literales de nivel superior y JSON de los bloques declarados. El análisis está acotado en longitud, profundidad y número de registros. Las cadenas, comentarios y funciones quedan fuera. No se ejecutan scripts.
- `NativeInternational.kt` contrasta la ficha con el documento. Las variantes progresivas, HLS o DASH deben tener una dirección HTTPS del editor, una extensión compatible con el tipo declarado y un reproductor visible o una acción o permiso de descarga. Las restricciones de reproducción, suscripción, acceso y DRM interrumpen el intento.
- `NativeInternationalFrame.kt` admite un único salto desde un artículo a un reproductor regional declarado. El marco de iQIYI exige la coincidencia del ID del enlace, el sufijo de reproducción, `qipuIdStr` y las dos copias del código numérico. Las imágenes HTTP se descartan. Una respuesta que solicita otro salto, identifica otro vídeo o cambia el archivo se descarta.
- `NativeEmbedMedia.kt` reconoce enlaces `download` y botones con permiso explícito dentro del bloque de un vídeo concreto de Vidio o de los sitios regionales. Los enlaces deben pertenecer al editor. Los botones deshabilitados, las fuentes contradictorias, los formularios, las rutas de API y las recomendaciones quedan fuera.
- `NativeEmbedPress.kt` comprueba el artículo activo antes de leer reproductores. Un marco de YouTube se consulta una sola vez con el modo restringido solicitado. Si solo queda la reproducción en la web, el enlace ofrecido debe coincidir con la identidad del marco. Ante una denegación posterior se cancelan las sugerencias pendientes.
- `NativeEmbedStudio.kt` lee el enlace de YouTube cuando el editor lo coloca en el bloque principal `yt_vm_video` del proyecto. Si la primera cabecera tiene una errata, se exige que la segunda y Open Graph coincidan con el nombre de la ruta y que WordPress identifique ambas cabeceras con el mismo proyecto. Para entregar formatos, la publicación de YouTube debe identificar el mismo proyecto por nombre y por vídeo. El avance se etiqueta «Vista previa» y la cola conserva el identificador del recurso.
- `NativeEmbedPreview.kt` verifica las pistas de los avances MP4 de WordPress antes de crear el selector y el plan. Pide una sola vez los primeros 16 KiB como máximo, sin redirecciones, y deja de leer al completar la tabla `moov` o llegar a los datos de vídeo. Solo marca «Sin audio» si conoce todas las pistas y encuentra vídeo sin una pista de sonido. Un reproductor silenciado con `muted` puede contener audio. Una tabla incompleta deja la información original sin cambios.
- `NativeInternationalCricket.kt` conserva los identificadores de la ruta de `PageMedia`. La dirección del manifiesto se usa en memoria según la declaración de ICC. Los informes omiten direcciones temporales, cabeceras, parámetros de sesión y respuestas completas.

## Validación

La medición inicial y el contraste regional permiten separar lo aportado por los nuevos lectores de lo que ya resolvía el motor. En el PC se contrastaron los documentos públicos sin sesión. Una lectura de 4 096 bytes del avance de «Loosely Translated» devolvió HTTP 206, tipo `video/mp4` y cabecera `ftyp`. Las muestras de Youku China y Tudou alternativo marcaron una restricción. Se detuvo la lectura de esas fichas.

| Prueba local | Qué comprueba |
| --- | --- |
| `NativeEmbedPressTest` | Avances de WordPress, fondos ajenos, reproductores y varias noticias en un documento. |
| `NativeEmbedStudioTest` | Vídeo de YouTube en la cabecera del proyecto, límites de tiempo, coincidencia del título y restricciones del proveedor. |
| `NativeEmbedPreviewTest` | MP4 con y sin sonido, opciones de conversión, plan de descarga, tablas incompletas, pistas protegidas, respuestas HTTP y cancelación. |
| `NativeEmbedNewsTest` | Galería de Bola, marcos de MThai, identidad al resolver YouTube y respuestas HTTP sin reintentos. |
| `NativeInternationalTest` y `NativeInternationalStateTest` | Regiones, declaraciones de identidad, archivos autorizados, listas ajenas y datos de reproducción sin archivos. |
| `NativeInternationalFrameTest` | Marco oficial de iQIYI, vinculación desde un artículo, restricciones de acceso, direcciones ambiguas y cambios de edición. |
| `NativeInternationalDownloadTest` | Controles públicos del editor con archivos explícitos y validación de la identidad de todas las secciones que contienen el control. |
| `NativeInternationalCricketTest` | Referencias del partido, clave de renovación, redirecciones, medios HTML y declaraciones contradictorias. |
| `NativeEmbedTest`, `NativeEmbedVidioTest`, `NativePlayerRouteTest` y `PageMediaTest` | Regresiones en lectores generales, variantes de Vidio y reproductores enlazados. |

### Pruebas públicas opcionales

Las pruebas de PC de `NativeInternationalPublicTest` se incluyen con `-PpublicTests=true`. Los informes de `app/build/reports/public/` contienen solo indicadores y recuentos. Estas pruebas consultan documentos sin iniciar sesiones, ejecutar scripts ni solicitar archivos de vídeo.

| Método | Qué consulta | Informe |
| --- | --- | --- |
| `publicCards` | Una ficha fija de Funny or Die y otra de iQIYI internacional. | `international-cards.tsv` |
| `publicIqFrame` | La ficha de iQIYI y el marco oficial, solo si el editor declara su dirección exacta con la misma identidad. | `international-frame.tsv` |
| `publicStudio` | Dos proyectos de cine y televisión enlazados en la portada de Funny or Die. Se detiene antes de abrir YouTube. | `international-studio.tsv` |

La prueba independiente `NativePublicPagesTest.playback` comprueba las rutas completas y el inicio del MP4 cuando está disponible.

| Ronda | Resultado observado |
| --- | --- |
| 332 en Android | MThai, Funny or Die e ICC ofrecieron formatos. Bola presentó la reproducción oficial. Las ediciones principales de Youku, Tudou e iQIYI quedaron sin un archivo identificable. |
| 333 en PC | Se leyó parte del avance de Funny or Die y se obtuvo una tabla de ICC con seis variantes de vídeo y una de audio. Tudou, Bola, Youku internacional e iQIYI internacional ofrecieron su reproductor. El marco de iQIYI confirmó el episodio y devolvió cero archivos. YouTube denegó la solicitud del vídeo enlazado por MThai. |
| 334alt en Android | Las ediciones internacionales de Youku e iQIYI ofrecieron el reproductor oficial. |
| 336s en PC | Se reconocieron dos avances con destino a YouTube, [Weird](https://funnyordie.com/studio/film/weird-the-al-yankovic-story/) y [No Activity](https://funnyordie.com/studio/television/no-activity/). El segundo proyecto especificó un inicio y un final para su fragmento. La prueba se detuvo en los enlaces. |
| 354 en Android | El MP4 de [Loosely Translated](https://funnyordie.com/studio/digital/loosely-translated/) midió 7 905 649 bytes. El archivo contenía una pista de vídeo y ninguna de audio, aunque el selector ofrecía conversión. Una lectura de cabecera en PC confirmó que `moov` ocupa los bytes 28 a 828 y contiene un único controlador `vide`. |
| 358 en Android | Se pausó la transferencia a los 512 bytes y se reanudó con otra instancia del motor. El archivo verificado conservó sus 7 905 649 bytes y su única pista de vídeo. El plan ya descartó el audio y las conversiones. En este MP4 fragmentado Android informó 6,006 s en la cabecera y encontró una última muestra a los 27,726 s. El lector de pistas deja la duración sin fijar para que la ruta común pueda medirla. |
| 360 en PC | Pasaron las 153 pruebas, incluidos los siete casos de `NativeEmbedPreviewTest`. Con una única pista de vídeo, el selector omitió las conversiones incluso al habilitarlas en los ajustes. Un avance silenciado con pista `soun` conservó la opción MP3. |
| 363 en Android | Tras pausar a los 512 bytes y reanudar con otra instancia, la ruta común reconstruyó el índice del avance fragmentado de Funny or Die. El archivo final midió 7 904 893 bytes. Android leyó 27,694 s y encontró la última muestra en 27,660 s. Se verificaron una pista de vídeo y cero de audio, como indicaba el selector. |

En la comprobación de Bola se leyeron también la ficha de Vidio y su marco oficial. Ambos documentos devolvieron HTTP 200. Ninguno declaró un archivo de vídeo ni un control de descarga asociado a la publicación. Cuando ambos enlaces identifican el mismo vídeo, se conserva la ficha pública de Vidio. Cada conclusión se limita a la publicación y el entorno utilizados. Una tabla de formatos, un avance o una lectura parcial no demuestran una transferencia completa.
