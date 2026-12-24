# Música pública

El motor de `NativeMusic*.kt` usa Kotlin, JSoup y `NativeWeb`. Las referencias de comportamiento se consultaron en `snaptube-analysis/jadx/sources/com/snaptube/video/videoextractor/impl/`.

* En `C5611w.java`, `f51708n` excluye secciones de perfiles como `spotlight`. `m64200C` busca la portada y el avatar. `m64202E` recorre las codificaciones de SoundCloud y `m64201D` ordena las opciones de audio. `f51711q` reconoce las tasas de audio, `f51712r` distingue avances y `m64207v` usa el título y convierte la duración a segundos.
* En `C5604p.java`, `mo63674v` compara la canción de la URL con `dns` dentro de `musicas` y toma `nome` y `mp3`.
* `com/snaptube/extractor/pluginlib/sites/resources/SiteInjectCode.java`, en `LOCAL_BUNDLE`, identifica enlaces de canciones en las filas `#js-cnt-musicas li` del antiguo dominio móvil. El lector de SnapSeal puede asociar un MP3 público a una de esas filas si contiene la dirección exacta de la canción y un único control de audio o enlace de descarga visible.
* `app/catalog/sites_catalog.json` identifica Bandcamp y Mixcloud como integraciones propias de SnapSeal. Se contrastaron con las páginas públicas de `app/src/androidTest/assets/public_media.json`.

## Contrato y límites

`supports` reconoce la forma del enlace. `extract` devuelve metadatos para `Metadata.read` y `NativeResolver` únicamente si localiza la fuente pública de esa grabación. El resultado es `null` si la ficha pertenece a otra pieza, faltan fuentes verificables o aún se procesa el archivo. Una denegación explícita de la pieza seleccionada, un formulario de acceso obligatorio o una redirección a una barrera de acceso producen `ProtectedMedia`. El motor detiene ese intento sin pedir el mismo contenido a otro lector. Las respuestas 404 y 410 indican un recurso ausente. Los demás códigos HTTP de error, incluidos 401, 403, 429 y 451, llegan al motor para que una denegación de acceso no active otro intento. También se propagan las cancelaciones y los errores de conexión. El límite del documento es de 4 MB. Se comprueba el destino de cada redirección. Las comprobaciones de audio y las páginas se procesan en memoria, sin almacenar el HTML, cookies ni claves. El motor tampoco ejecuta scripts de las páginas.

| Proveedor | Datos que reconoce | Límites |
| --- | --- | --- |
| SoundCloud | Búsqueda pública, pistas y listas en `__sc_hydration` y JSON-LD. Comprueba el enlace permanente, el artista y los archivos públicos de `sndcdn.com`. | Omite enlaces de API, pistas privadas, bloqueadas o que deshabilitan la descarga o la reproducción. No solicita claves de cliente. |
| Palco MP3 | Lee el artista y la pista de `_palcoq`, `__APOLLO_STATE__`, `__NEXT_DATA__`, JSON-LD y filas de canciones. Elige un único MP3 público antes del HLS de la misma pieza. Admite listas de la página del artista. | La URL canónica y `og:url` deben corresponder a la publicación. Se excluyen archivos con credenciales, referencias temporales y pistas restringidas. |
| Bandcamp | Canción o álbum del artista en `data-tralbum`. Comprueba `title_link`, identificadores de pista y archivo público MP3 de 128 kbps. | Evita elegir otra fila por posición. Excluye pistas privadas, sin publicar, en procesamiento o con reproducción deshabilitada. |
| Mixcloud | Solo el MP3 de `previewUrl` en `audio-previews.mixcloud.com` del programa público cuyo autor y ruta coinciden. | Siempre indica «Vista previa». Omite emisiones bloqueadas, privadas, exclusivas y los datos internos de reproducción. |

La búsqueda acepta páginas desde cero. Las peticiones iniciales a SoundCloud solicitan el mismo documento público de escritorio que `PublicSearch`. Las redirecciones de búsqueda deben conservar `/search/sounds` y la consulta exacta en los dominios de SoundCloud canónico, `www` o `m`. Conserva el orden de la primera lista de resultados servida por SoundCloud, elimina repeticiones y descarta recomendaciones. La siguiente página queda vacía cuando se agota esa lista. Un documento con solo la navegación pública de cuatro destinos y ninguna fila indica una búsqueda sin coincidencias. No activa el motor alternativo.

`collection` acepta listas de SoundCloud, álbumes de Bandcamp y páginas de artista de Palco MP3. La posición inicial es 1. La cuenta `received` avanza por todas las filas de la ventana, incluso las que solo tienen un identificador interno y se omiten de `clips`. El máximo es 250 filas por petición y 5 000 por colección.

Se comprueba primero la identidad de la publicación. `checkMusicAccess` distingue entre un permiso denegado y la ausencia de metadatos. En las colecciones, `publicMusicRow` descarta cada pista restringida sin renumerar las filas restantes. El bloqueo explícito de la colección completa sí interrumpe la lectura. En Bandcamp, tanto la ficha musical como `PageMedia` emplean `bandTrack` para cotejar la URL de la pista, los identificadores y el estado de codificación. Una fila única de otra canción tampoco sirve como sustituto.

En Palco MP3, una recomendación con otro enlace permanente o autor no determina los permisos de la pista solicitada. El botón de descarga debe compartir la fila con su enlace. En SoundCloud se descartan las alternativas protegidas. Si todas las variantes de la pista están protegidas, la lectura termina con `ProtectedMedia`. En Mixcloud se distingue entre un programa sin datos suficientes y otro marcado como privado, exclusivo o no reproducible.

### Identidad de la pista y reproductores incluidos en artículos

Cada documento musical debe identificar la misma pista en todos sus enlaces canónicos y en las declaraciones de URL de Open Graph. La comprobación incluye SoundCloud, Mixcloud, Bandcamp y Palco MP3. Si dos declaraciones señalan canciones distintas, la selección se detiene.

El lector de SoundCloud acepta los campos del registro en cualquier orden dentro de la lista de hidratación publicada. Solo revisa registros de primer nivel de la clase solicitada. Una recomendación anidada, una llamada a una función o una expresión que transforme la lista no aportan fuentes. Dos declaraciones incompatibles de la misma canción se consideran ambiguas. Una prohibición de descarga explícita en cualquiera de ellas tiene prioridad.

Los reproductores de SoundCloud y Mixcloud pueden enlazar la dirección pública de una sola pista. Se abre el enlace permanente de esa pista. Se omiten los destinos de API, listas, acortadores, parámetros repetidos y redirecciones indicadas dentro del propio parámetro. En un artículo compatible, también se admiten los enlaces de reproductor que señalen una canción individual de Bandcamp o Palco MP3. El lector de música determina si hay una fuente pública o una vista previa. La cola conserva el artículo de origen y la identidad de la pista.

Los siete casos locales de `NativeMusicPublicTest` pasaron en QA184. Cubren el reconocimiento de las fichas, la selección exacta de canciones, las posiciones de listas con filas omitidas, las respuestas contradictorias y los reproductores sin necesidad de red.

### Pistas y álbumes de SoundCloud

`NativeMusicFields.kt` lee asignaciones literales de `__sc_hydration` en el nivel superior de un script local. Ignora cadenas, comentarios y cuerpos de funciones. `NativeMusicSound.kt` comprueba el enlace de la grabación y, cuando se declaran, el tipo de registro, el identificador, el nombre de la ruta y la identidad del artista. Conserva el enlace canónico de la canción al recibir una dirección móvil o un reproductor que la identifica de forma inequívoca.

En una ficha JSON-LD, `MusicRecording` y `AudioObject` tienen que identificar la canción o heredarla de su página. El lector admite un archivo declarado mediante `DownloadAction` o una dirección de contenido acompañada de permiso de descarga. Un reproductor de otra canción invalida esa declaración. En los datos de hidratación, las direcciones de audio deben pertenecer a la red de medios de SoundCloud y mantener la coherencia entre ruta, tipo de archivo y protocolo. Se descartan los enlaces temporales, las redirecciones indirectas y los métodos de API.

La selección da prioridad a las versiones completas. Entre ellas prefiere la descarga declarada, después el audio progresivo y por último HLS. Cuando hay dos variantes equivalentes elige la de mayor tasa declarada. El indicador de avance se conserva si el sitio acorta la duración de una variante o marca la pista como muestra, incluso cuando otra propiedad vuelve a mencionar la misma dirección. Si una variante protegida repite la dirección de otra fuente, el lector excluye esa dirección en todas sus apariciones. Los MP3 siguen pasando por la comprobación de cabecera.

Si la publicación identifica la canción con un ID numérico y autoriza la descarga, el selector puede presentar hasta tres archivos directos de esa pista. La duración del principal debe ser conocida. Las demás opciones deben distinguirse por su extensión o tasa declarada. Un MP3 con dos tasas contradictorias para la misma dirección pierde la etiqueta de calidad. El lector excluye como alternativas las muestras, otras listas HLS y los grupos con la misma etiqueta ambigua. Una muestra identificada por `snipped`, `SNIP` u otra marca de avance en la pista, su grupo de audio o su codificación conserva esa condición.

El lector comprueba primero el MP3 principal. Las verificaciones de cabecera de las alternativas son secuenciales y comparten un plazo de dos segundos. Para incluir otro MP3 se exige tamaño positivo y duración medida compatible con el principal, con tolerancia de dos segundos o el 2 %. Si falta una cabecera o una alternativa devuelve 404 o 410, se conservan las opciones ya verificadas y se detienen las consultas. Una denegación, cancelación del usuario o error de transporte se propaga al motor. Las pistas de una sola calidad, las listas y las fichas con reproductor oficial mantienen su recorrido habitual.

Cada selector `music-sc-file-…` identifica la pista, su enlace canónico, el archivo, la extensión, la tasa y su condición de avance. Una reorganización de las variantes permite reanudar la selección exacta. Sustituir el archivo por otro con la misma etiqueta invalida esa selección. Los trabajos antiguos con identificador por extensión, como `music-sc-mp3`, conservan la coincidencia por etiqueta en la misma publicación cuando hay una sola opción compatible. Para un MP3 directo antiguo, si se conocían los bytes exactos y el nuevo archivo también declara su longitud exacta, deben coincidir. Se omiten las estimaciones y los tamaños desconocidos.

Para las listas, una fila con solo un identificador se puede completar si la misma página contiene un registro de esa pista sin contradicciones y con enlace público. Se desestima cualquier registro sin una posición en la lista. Las colecciones de JSON-LD admiten `MusicAlbum` o `MusicPlaylist`, incluidas las posiciones explícitas de `ItemList`. Una posición omitida conserva su lugar al paginar.

En una consulta directa, `NativeResolver` puede recibir `PublicPlayers` cuando la canción identificada declara `streamable=true` o un reproductor oficial de la misma pista y falta un archivo descargable. Si está activada la compatibilidad, el motor comprueba antes sus resultados. La opción de reproducción queda fuera de las renovaciones, los artículos integrados y los intentos con denegación de acceso, fallo de red o cabecera MP3 inválida.

En la ronda 244, el navegador detectó «Mezzo Valzer» a los 2 817 ms y el selector llegó a «Reintentar». Los contadores del documento indicaban un reproductor y metadatos de audio. En QA86 la página había respondido con HTTP 200 y una sola referencia en `__sc_hydration` dirigida a la API del proveedor, sin MP3 ni HLS públicos. En QA144 el modo de compatibilidad encontró una restricción. Estas observaciones no acreditan que la muestra pueda descargarse.

`NativeMusicSoundTest` usa documentos y respuestas de red simulados. Cubre denegaciones, errores HTTP, cancelación, ausencia de archivo, conflictos de identidad, avances, formatos declarados, reproductores y filas incompletas de listas. En QA259 pasaron sus primeros 15 casos y otros 37 de `NativeMusicTest`, `NativeMusicPublicTest` y `NativeSiteDispatchTest`. El caso sobre archivos protegidos repetidos se agregó después de esa ejecución.

En QA399 pasaron 108 pruebas locales, incluidas las 16 de `NativeMusicSoundTest` y las primeras siete de `NativeMusicSoundFormatsTest`. Con una pista sintética de 150 segundos el selector conservó tres MP3 de 192, 128 y 64 kbps, cada uno con su URL y su plan directo. En QA405 pasaron los nueve casos de `NativeMusicSoundFormatsTest` y los diez de `NativePlanTest`. Se comprobó que una alternativa ausente conserva el MP3 principal y que una diferencia de un byte entre longitudes exactas invalida la opción antigua. Estas pruebas no demuestran que la muestra «Mezzo Valzer» ofrezca dichas calidades.

### Páginas de artista de Palco MP3

La ruta pública `/artista/` abre una colección. La ruta `/artista/cancion/` abre una pista. La cola del reproductor clásico contiene el artista, el orden de las canciones y sus identificadores. El lector compara el identificador del artista con la página antes de formar enlaces públicos a partir de las dos partes de la ruta. Si la fila publica un enlace, también debe coincidir. Para la vista anterior de `#js-cnt-musicas`, exige el enlace de cada canción y una referencia al artista de la página. No usa botones de otras filas.

`NativeMusicPalcoList.kt` conserva las posiciones de las filas ocultas o restringidas. Si hay varias listas incompatibles para el mismo artista, no elige una arbitrariamente. Enumerar una colección no solicita el audio de sus pistas.

`NativeMusicPalcoPage.kt` comprueba `MusicRecording` y `AudioObject` explícitamente asociados a la página, también dentro de `@graph` o `mainEntity`. Diferencia las versiones MP3 y HLS. El MP3 pasa por la verificación acotada de cabecera. Un avance sigue etiquetado como tal. Sin archivos declarados, el lector devuelve ausencia de fuente. No ejecuta el reproductor del sitio ni construye direcciones de servidores de audio, consultas de API o rutas de feeds.

## Duración y avances

La propiedad `snap_preview` y el prefijo «Vista previa · » identifican un avance. Se conserva la duración real del archivo cuando puede medirse. Si se desconoce, un avance lleva duración cero. Una muestra de 21 segundos nunca se presenta con la duración de un programa de una hora.

`NativeMusicMp3.kt` lee hasta 32 KiB al inicio. Si la imagen o las etiquetas ID3 ocupan el primer bloque, usa un segundo rango de hasta 32 KiB desde el inicio de audio declarado, con un salto máximo de 8 MiB. Comprueba el tamaño, la posición y la coherencia de la etiqueta HTTP. Busca tramas MPEG consecutivas y usa la cuenta de tramas Xing o Info cuando existe. Si un fragmento conserva una cabecera de longitud completa incompatible con los bytes disponibles, se rechaza. En ausencia de esas etiquetas estima la duración si hay suficientes tramas de tasa constante. La estimación tiene un margen de dos segundos o del 2 % de la duración declarada. En Bandcamp, si falta una duración fiable se mantiene la indicación de avance.

### Fichas de Shazam y Deezer

Las [fichas musicales](MOTOR_FICHAS.md) distinguen la duración de la canción del avance que puede escucharse al pulsar el botón. Para identificar una grabación, el lector coteja `url`, `@id` y `mainEntityOfPage` del registro `MusicRecording` de JSON-LD. Solo el elemento principal de una `WebPage` identificada puede heredar su dirección. Dos declaraciones idénticas de la canción se cuentan una vez. Un conflicto de identidad deja disponible la información general de la cabecera y suprime el avance.

En Shazam el avance debe coincidir con el título, los intérpretes y el identificador de canción o pista cuando se declara. El lector admite JSON literal y entradas literales de `self.__next_f.push`. Omite recomendaciones, scripts externos y expresiones que añadan código. En Deezer se acepta una sola dirección de avance de Open Graph en la cabecera de la página. Una restricción explícita detiene la consulta.

El reproductor temporal admite hasta 2 400 000 bytes. Cuando se conoce la longitud, recibe el archivo directamente en el búfer de reproducción y comprueba que el cuerpo haya terminado. Las muestras M4A de Shazam deben ofrecer un índice `moov` de hasta 512 000 bytes, una sola pista de audio `soun` con entrada `mp4a` y datos `mdat`. El lector recorre hasta 128 bloques de primer nivel por sus tamaños y valida la estructura de la pista. Un bloque de protección como `sinf` dentro de la entrada de audio impide la reproducción. La misma palabra en el título o en el audio comprimido carece de ese significado. El índice puede aparecer antes o después de los datos.

En el teléfono, QA393 devolvió solo fichas con artista y duración para Shazam y Deezer. Spotify indicó una restricción. Las muestras de Anghami de vídeo y episodio no aportaron una ficha. No se verificó reproducción ni descarga de esas muestras.

QA404 pasó 120 pruebas locales sin omisiones. Incluyó los seis casos de identidad de `NativeOpenMusicRecordingTest` y seis de `NativeOpenMusicPreviewTest` con estructuras sintéticas. El lector distingue un grupo de recuperación de AAC de otro que declara cifrado y descarta índices fragmentados. También pasaron las siete pruebas de los avances de vídeo de `NativeEmbedPreviewTest` y diez de `NativeArchiveTracksTest`, que usan el lector de cabeceras en el modo habitual.

## Comprobación

`NativeMusicTest` se ejecuta en la JVM con datos sintéticos, sin peticiones externas. Prueba la identidad de pista y autor, los bloqueos, los avances, la paginación, el análisis de MP3 y la compatibilidad del resultado con `Metadata.read`.

La revisión sin red de los permisos y las muestras pasó 54 pruebas en JVM. Se ejecutaron 27 de `NativeMusicTest`, 10 de `PageMediaTest`, 13 de `NativeEmbedTest` y dos de cada una de las clases `CarouselSourceTest` y `SpotlightTest`. Las pruebas verifican que las restricciones de elementos relacionados no se trasladen a la pieza pública y que una negativa sobre esa pieza no se confunda con una ficha incompleta. Esta ejecución se hizo con documentos sintéticos, sin comprobar la disponibilidad actual de los proveedores.

La ampliación de Palco MP3 pasó las 27 comprobaciones de `NativeMusicTest` y las ocho de `NativeMusicPalcoTest` con Kotlin y JUnit locales. Los casos nuevos cubren el artista, los desplazamientos de la lista, la identidad de los botones, las denegaciones, la preferencia de MP3 sobre HLS, los parámetros de sesión y una página que apunta a otra ruta.

La clase opcional `NativeMusicPublicCheck` permite contrastar las cuatro muestras públicas del catálogo desde el PC. Se pueden indicar los nombres de sitio o las opciones `search` y `album` para limitar la ejecución. Solo imprime el resultado, títulos, duraciones y cantidades.

La prueba de Android `NativeMusicProbeTest#publicAudioStructure` requiere `-e musicProbe true` y usa las cuatro muestras de `public_media.json`. Escribe `cache/music-probe.tsv` en el almacenamiento interno de la aplicación. El informe se limita a estados, recuentos y dominios públicos de las fuentes identificadas en los elementos de audio, metadatos, JSON-LD, `__NEXT_DATA__`, `PageMedia` y el lector de cada sitio. No incluye títulos, cabeceras, rutas, consultas ni contenido de las respuestas.

En una comprobación anterior con Kotlin y Java en PC el 19 de diciembre de 2026 pasaron las 23 pruebas sintéticas de aquella versión. Estas observaciones web dependen de la disponibilidad del proveedor y la red. La sonda lee cabeceras y fragmentos pequeños de audio, sin descargar los archivos completos.

| Muestra | Resultado observado |
| --- | --- |
| SoundCloud, búsqueda de «ambient» | 8 y 2 pistas en las primeras páginas, 10 direcciones distintas. |
| SoundCloud, «Mezzo Valzer» | Metadatos públicos sin fuente directa habilitada para descarga. |
| Palco MP3, «Cuida bem dela» | HTTP 403 en PC. La selección de la pista y el respaldo de reproductor se probaron con documentos sintéticos. |
| Bandcamp, «Lanius (Battle)» | Duración declarada de 260,877 s y 261 s medidos. El bloque ID3 terminaba en el byte 132 106. Se conserva el título original. |
| Bandcamp, «FTL Advanced Edition Soundtrack» | 4 pistas en la primera ventana solicitada de un total de 9. |
| Mixcloud, «Cryptkeeper» | Avance MP3 de 21 s etiquetado como tal. |

### Contraste con el dispositivo

En la ejecución Android QA81 las cuatro páginas respondieron con HTTP 200. Bandcamp expuso el MP3 y Mixcloud el avance. La página móvil de SoundCloud expuso información de la pista, sin archivo público directo. Palco devolvió un documento sin URL canónica, sin elementos de audio, sin `_palcoq`, sin JSON-LD, sin `__NEXT_DATA__` y sin resultados en `PageMedia`. El estado HTTP de una página por sí solo no acredita que contenga una canción descargable.

Al contrastar la búsqueda de SoundCloud desde el PC, la solicitud con un agente Android recibió una redirección 307 a `m.soundcloud.com`. La solicitud con el agente público habitual de la búsqueda de SnapSeal obtuvo 200 y la lista HTML ordenada. «Jazz» produjo diez resultados. «Jazz música en español» devolvió una página válida sin canciones, con ambas codificaciones del espacio, `+` y `%20`. Se conserva literalmente el texto escrito por el usuario.

En QA84, la prueba de Android `NativeMusicProbeTest` obtuvo ocho canciones de «ambient» desde el teléfono. `DiscoveryNetworkTest` recibió dos páginas de tres canciones sin coincidencias repetidas para «creative commons music». También comprobó siete sugerencias en una consulta independiente de «Blender Open». La muestra «Mezzo Valzer» siguió sin ofrecer audio directo y la de Palco continuó sin una fuente pública. Bandcamp y el avance de Mixcloud superaron la comprobación de cabecera MP3.

El ensayo `DownloadProbeTest#eligibleSamples` de QA84 recibió un fragmento de 131 072 bytes de Bandcamp con cabecera ID3 y 21 046 bytes del avance de Mixcloud. Las dos muestras sin fuente directa, «Mezzo Valzer» y «Cuida bem dela», no produjeron archivos. Esta prueba de fragmentos no certifica la descarga completa ni la reproducción de cada canción.

### Comparación con las muestras musicales de QA144

En QA144, Kotlin leyó 32 768 bytes de Bandcamp y 69 765 bytes de la vista previa de Mixcloud. Ambos enlaces siguen identificando la misma pista en el lector. Ahora se descarta la página si cualquiera de sus declaraciones canónicas apunta a otra canción. La muestra de SoundCloud recibió una restricción en el modo de compatibilidad. El cambio de lectura de metadatos mantiene ese control. Esta revisión de rutas y documentos locales no repitió las transferencias.

### Palco MP3 en el teléfono

En QA144, la muestra «Cuida bem dela» produjo un fragmento de audio ID3 de 40 960 bytes en modo de compatibilidad. El motor Kotlin no identificó una fuente para esa pista. La comprobación opcional `NativeMusicPalcoProbeTest#publicDeclarations` usa `-e palcoPublic true`, se limita a la página de la muestra de `public_media.json` y guarda contadores fijos en `cache/palco-public.tsv`. No consulta archivos, páginas enlazadas ni scripts.

QA152 descartó la página por identidad. En QA153 el documento tenía 64 644 caracteres y dos bloques JSON. Ni la URL canónica ni `og:url` identificaban la ruta solicitada. El HTML no contenía el identificador de la canción, enlaces a otras pistas del artista, reproductores de audio, MP3, HLS o referencias a feeds. El lector conserva el rechazo de esa página. Las mejoras de listas y formatos se verificaron con documentos locales simulados. No acreditan reproducción nativa de esta muestra.

### Segunda canción en el 21121210G

La primera dirección continuó remitiendo a otra ruta. Probamos otra [publicación de «Cuida bem dela»](https://www.palcomp3.com.br/ciadavaneira/cuida-bem-dela/), del artista Cia da Vaneira. La [guía del sitio](https://www.palcomp3.com.br/blog/baixar-musicas-do-palco-mp3-no-celular/) explica la descarga de canciones. La disponibilidad de cada archivo se contrasta en su ficha.

`NativeMusicPalcoState.kt` interpreta el literal JSON de la página sin ejecutar scripts. Busca `ROOT_QUERY`, la consulta del artista y la consulta de la canción por sus nombres de ruta. Valida el tipo y el identificador de cada referencia, la coincidencia de la canción, los permisos y la dirección HTTPS del audio. En esta estructura se exige `downloadAllowed=true`. Solo se admite el nombre exacto `palcocdn.akamaized.net` además de los dominios originales. Una ruta con componentes `..` o separadores codificados se descarta.

En la [ficha del artista](https://www.palcomp3.com.br/ciadavaneira/) se siguió la lista ordenada de canciones. El grupo de tres videoclips se omitió. La lista conserva la posición de cada fila restringida y solo ofrece pistas presentes en el documento. La prueba de la ronda 236 contó 13 canciones y una coincidencia. El lector Kotlin, sin adaptador, comprobó un fragmento de 74 960 bytes con cabecera ID3 en un directorio temporal. La prueba no guardó la canción completa.

La ficha incluye metadatos de grabación antes de montar el reproductor. En la ronda 227 se esperó hasta la pulsación manual. En la ronda 238, el navegador ofreció automáticamente la pista a los 1 561 ms y mostró los controles de formato a los 2 700 ms. Son observaciones individuales con perfiles vacíos. Las pruebas `NativeMusicPalcoStateTest` cubren selecciones ambiguas, denegaciones, caminos no válidos, artistas ajenos y listas incompletas.
