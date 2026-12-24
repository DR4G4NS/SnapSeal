# Fichas musicales y archivos públicos de Drive

SnapSeal comprueba en Kotlin los enlaces de Shazam, Deezer, Spotify, Tidal, Anghami y Google Drive. Consultar una ficha musical no inicia una descarga. Ninguna URL de avance se envía al selector de formatos.

## Uso

1. Busca el servicio en **Sitios web**. Mantén pulsado el icono y elige **Pegar enlace** o abre el formulario habitual para pegar una dirección.
2. Para una canción, álbum, artista, lista, vídeo o episodio reconocido, el botón cambia a **Ver ficha**. El título y el artista son los que publica el sitio. La duración indicada corresponde a la publicación.
3. **Escuchar avance** solo aparece si la ficha incluye un fragmento verificable. El lector lo pide al pulsar ese botón. El reproductor lo limita a 30 segundos, se detiene al salir de la ficha y libera el audio cuando la aplicación pasa a segundo plano.
4. Si hay un reproductor oficial asociado al mismo elemento, **Abrir reproductor oficial** lleva al sitio. El botón inferior abre la publicación en el navegador. Si la identidad no se confirma, se ofrece abrir la dirección original sin mostrar otra canción.
5. Para Tidal, pega directamente una URL pública en el formulario de enlaces. SnapSeal muestra la información verificable de la publicación, sin ofrecer avances ni transferencias. Esta ruta no tiene un icono de portada.
6. En Anghami, **Formatos de descarga** solo aparece cuando la publicación identifica una descarga pública permitida. Si el episodio ofrece un archivo de audio verificado, también aparece **Reproducir en línea**. La ficha permite abrir la dirección oficial aunque no se encuentre ningún formato.
7. Dentro de un álbum o una lista, pulsa una pista para consultar su ficha. **Mostrar más pistas** añade hasta doce filas ya leídas. El botón Atrás recupera la misma lista en la posición anterior.

En el panel de medios del navegador, las fichas reconocidas tienen la acción **Ver ficha** y conservan el acceso a las fotos. No se listan los avances de los reproductores como pistas descargables.

## Cómo se reconocen las fichas

Se contrastaron los nombres de servicio y las formas de sus enlaces con las clases del árbol local `snaptube-analysis/jadx/sources/p396o/`. El lector usa el HTML público de cada ficha. No ejecuta código de la APK, invoca servicios privados ni busca sustitutos en otra plataforma.

| Servicio | Referencia de rutas | Alcance del lector |
|---|---|---|
| Shazam | `f8a.java`, línea 19 | Canciones por identificador en `song` y `track`. Comprueba el enlace canónico y el objeto `MusicRecording` de JSON-LD. Un avance tiene que pertenecer al mismo título e intérprete y proceder de la dirección de muestra declarada. |
| Deezer | `x52.java`, líneas 26 y 150 | Canciones, álbumes, artistas, listas y programas. Reconoce la referencia de audio de Open Graph para canciones y el reproductor público si coinciden el tipo y el identificador. |
| Spotify | `ypa.java`, línea 15 | Canciones, álbumes, artistas, listas, programas y episodios. Reconoce los enlaces oficiales con región o reproductor incorporado. Si el marcado de una canción identifica un avance inequívoco, puede ofrecerlo por separado. |
| Tidal | `ycb.java`, línea 24, subclase de `p07` | Solo por enlace manual en `tidal.com`, `www.tidal.com` o `listen.tidal.com`. Reconoce rutas de canción, vídeo, álbum, artista, lista, contenido publicado y mezcla con o sin `browse`. También reconoce una canción dentro de su álbum. Solo información. |
| Anghami | `snaptube-apktool/assets/full_sites.json`, entrada 31, y las dos muestras locales de vídeo y episodio | Fichas por tipo e ID numérico. Reconoce canciones, vídeos, episodios, listas, álbumes, artistas y podcasts. |

`NativeOpenMusic.link` reconoce páginas HTTPS en hosts concretos, omite parámetros de seguimiento antes de pedir el HTML y conserva la identidad de la publicación en las redirecciones. Un enlace corto solo puede pasar a una publicación del mismo servicio. El lector se detiene al encontrar otra plataforma, una identidad diferente, una solicitud de cuenta, una barrera de acceso, una prohibición de descarga o DRM. Los álbumes y las listas no heredan el avance de una pista recomendada.

`NativeOpenMusicPreview` recibe como máximo 2 400 000 bytes en memoria, comprueba el tipo, el encabezado binario y la longitud de la respuesta y rechaza entregas parciales. La dirección de audio se utiliza tal como la publica el servicio, con validación de origen y ruta. El reproductor temporal de Media3 no crea elementos de biblioteca, transferencias, cola ni historial. No hay reproducción automática. La presencia de una referencia en el HTML no acredita que el servidor vaya a entregar audio.

### Avances de Deezer en Android 17

En las dos fichas de prueba, `og:audio` identificaba la propia página web de la canción. El avance se encontraba en `music:preview_url:url` y la ficha lo declaraba como `audio/mp3`. El lector exige una referencia única de la cabecera, un tipo MP3, el dominio de avances permitido y la identidad de la grabación. Si otras etiquetas de audio apuntan a una canción distinta o declaran otro archivo, conserva la ficha sin botón de avance. El control del reproductor usa el mismo límite de 30 segundos.

En las pruebas de Android se procesaron dos fichas con Kotlin y se verificó la reproducción desde memoria con Media3 y volumen cero. El reproductor avanzó más de 500 ms en ambos casos y se liberó. No se creó ningún archivo ni entrada en la cola.

| Obra de Scott Buckley | Ficha | Recepción del avance | Duración del avance |
| --- | ---: | ---: | ---: |
| [This Too Shall Pass](https://www.deezer.com/us/track/1205610772) · [autor y licencia CC BY 4.0](https://www.scottbuckley.com.au/library/this-too-shall-pass/) | 1 240 ms | 1 619 ms | 29,988 s |
| [Convergence](https://www.deezer.com/us/track/3929080151) · [autor y licencia CC BY 4.0](https://www.scottbuckley.com.au/library/convergence/) | 1 021 ms | 1 266 ms | 29,988 s |

Las grabaciones constan también en MusicBrainz para [This Too Shall Pass](https://musicbrainz.org/recording/2edc188e-8632-4e3d-a61f-7e00ec1092d2) y [Convergence](https://musicbrainz.org/recording/a8e7715d-d8b9-4af9-aaa1-40bd2b3d73f3). Las pruebas solo consultaron sus fichas y los fragmentos que ofrecían.

### Álbumes y listas

En Deezer, Spotify, Tidal y Anghami, `NativeOpenMusicCollection.kt` lee las pistas que el documento HTML asocia a una publicación concreta. Comprueba la dirección canónica y busca un objeto JSON-LD `MusicAlbum`, `MusicPlaylist` o `ItemList` con esa identidad. Admite `track`, `tracks`, `itemListElement` y `ListItem.item`. Si el documento no declara una lista estructurada propia, también puede utilizar los enlaces `music:song` de Open Graph presentes en la cabecera. Los enlaces de recomendaciones quedan fuera.

Cada fila exige una URL pública del mismo servicio y una ruta reconocida. El lector mantiene la numeración original cuando oculta una pista y admite repeticiones legítimas. Una pista marcada como privada sigue oculta si vuelve a aparecer con otro prefijo regional o dominio del mismo servicio. Omite posiciones contradictorias y listas incompatibles. Descarta los enlaces cortos sin identificar, las direcciones privadas y las filas restringidas. Las restricciones de la página o de la colección detienen la consulta. Una lista puede incluir vídeos o episodios si el proveedor los identifica expresamente.

La ficha conserva hasta 500 filas del HTML recibido. Muestra los nombres y duraciones declarados y usa el número de pista si falta el título. Los controles de accesibilidad indican la posición y el destino de cada fila. Abrir una pista valida de nuevo su tipo e identificador. La lista no hereda archivos ni avances de los elementos que contiene. El lector no solicita páginas adicionales, portadas ni pistas en segundo plano. Si faltan enlaces identificables, sigue disponible la ficha general y, si corresponde, el reproductor oficial.

### Anghami

El lector comprueba el ID y el tipo de la página antes de presentar sus datos. Un reproductor de `play.anghami.com` solo se ofrece si el documento declara su ruta y coincide la publicación. Para canciones, vídeos y episodios se leen los objetos públicos de JSON-LD y los enlaces visibles de descarga asociados al mismo ID. Son válidos un permiso afirmativo sobre `contentUrl`, una acción `DownloadAction` que identifica el archivo o un enlace `download` de la propia pieza. Los archivos enlazados en el HTML deben alojarse en HTTPS de Anghami, sin datos privados ni parámetros temporales. Una URL de audio en Open Graph o un reproductor sin permiso de descarga conservan la ficha. Los avances, las muestras, los archivos de otra pieza, las fuentes ambiguas y las restricciones quedan fuera de la cola.

La ficha entrega los formatos disponibles al selector sin repetir la consulta. Al guardar, el motor vuelve a resolver la publicación y valida la opción conservada. Las formas `/video/1307374051` y `/episode/94161992` proceden de `public_media.json` y `additional_media.json`. Las comprobaciones anteriores de [cobertura](COBERTURA.md) no obtuvieron archivos para esas dos muestras.

#### Episodios de podcast

`NativeOpenMusicEpisode.kt` comprueba la URL de publicación, el ID y los datos de [PodcastEpisode](https://schema.org/PodcastEpisode) de la ficha. Acepta el episodio principal de `WebPage` y las variantes explícitas en `audio`, `associatedMedia` y `encoding`. Si el documento confirma la publicación pero faltan los campos de título y autor, el lector puede usar un único encabezado visible y el enlace al artista anterior a la siguiente sección. Descarta los episodios recomendados y las duraciones de otros elementos.

`NativeOpenMusicRss.kt` puede leer un único documento RSS cuando la ficha ya identifica el episodio, no hay una oferta directa que resolver y se declara una fuente mediante un enlace alternativo en la cabecera o `webFeed` de [PodcastSeries](https://schema.org/PodcastSeries). Debe ser HTTPS de Anghami o del dominio exacto del editor acreditado en esa ficha. La consulta admite hasta 1 500 000 bytes y 500 entradas. No se siguen redirecciones, secciones de recomendaciones ni enlaces de actualización de la fuente.

La selección requiere un título coincidente y la URL del episodio o un GUID indicado en la ficha. El lector exige un único adjunto de audio `enclosure` con dirección pública, tamaño positivo y tipo compatible. Estos campos siguen la [especificación RSS 2.0](https://www.rssboard.org/rss-specification). Si ambas fuentes publican la duración, se admite un segundo de diferencia. Se descartan adjuntos duplicados entre episodios, avances, consultas temporales, sitios ajenos y contenido restringido.

La ficha no abre automáticamente el audio. La reproducción en línea pasa por el reproductor normal de SnapSeal. Para la cola de descarga, la clave de selección de un episodio incluye su ID y el conjunto ordenado de archivos admitidos. La posición de las variantes puede cambiar. Sustituir un archivo por otro de la misma extensión invalida la selección anterior.

En la comprobación QA239 del teléfono, `AnghamiEpisodeProbeTest#publicEpisodeFields` recibió el documento del [episodio de Apollo 13](https://play.anghami.com/episode/94161992). Los contadores no detectaron encabezado, URL canónica, objeto de episodio, reproductor, archivo ni fuente RSS. Se detuvo la prueba tras esa única página. Las versiones indexadas de esa publicación y de [From Beirut to Mars](https://play.anghami.com/episode/1211882182) mostraban encabezado, artista y recomendaciones. Esos datos no acreditan permiso de descarga. La sonda es optativa, utiliza `anghamiEpisode=true` con Wi-Fi sin medición y guarda solo contadores en `cache/anghami-episode.tsv`.

QA242 pasó siete pruebas de `NativeOpenMusicEpisodeTest` y siete de `NativeOpenMusicRssTest` sobre identidad, permisos, archivos, restricciones y límites de las respuestas. Las cuatro pruebas de `OpenMusicAnghamiHostTest` pasaron con Robolectric. En el episodio con audio autorizado se mostró el botón de reproducción y se abrió el selector de formatos. En el episodio que solo identificaba el reproductor oficial se ocultaron ambas acciones. Estas pruebas usaron documentos sintéticos.

En QA243 del teléfono pasó `AnghamiEpisodeProbeTest#localEpisodeAndFeed` sin red ni argumentos. Una ficha y un RSS locales permitieron verificar la pista de audio, el plan de descarga y el rechazo de una selección después de sustituir el archivo por otro MP3. La prueba no reprodujo ni descargó un episodio real.

## Google Drive

La referencia local `com/snaptube/video/videoextractor/impl/google/GoogleDriveCodec.java` identifica este proveedor y los tipos de medios. La implementación propia `NativeDrive` reconoce los enlaces de vista pública y los archivos directos de Drive. Compara el identificador de la URL con el del documento y los destinos declarados por el visor. No inventa una ruta de descarga para un identificador.

El lector comprueba archivos de audio y vídeo con una lectura inicial acotada. Si recibe HTML en lugar de datos identifica avisos de acceso y formularios de confirmación. Ante una confirmación interrumpe el análisis y muestra **Google Drive necesita tu confirmación en el navegador.** No envía el formulario, lee credenciales ni intenta otra vía. Las carpetas, documentos ofimáticos, enlaces privados o referencias ambiguas no generan una oferta.

El 19 de diciembre de 2026, la muestra pública de Big Buck Bunny del [directorio original](SITIOS.md) ofreció en el PC un descriptor de vídeo y una referencia al archivo. El destino devolvió HTML con un formulario de confirmación. La comprobación terminó allí sin obtener vídeo. Este resultado se distingue de la detección anterior de metadatos en el motor de compatibilidad.

## Resultados del 19 de diciembre de 2026

Las 39 muestras de `public_media.json` conservan el orden y la función originales. Las tres direcciones públicas de `open_music.json` son independientes. El resultado de cada lector se refiere a la respuesta de aquella consulta, sin sesión, y no acredita una descarga o una reproducción.

| Servicio | Portada en Android | Ficha con Kotlin en el PC | Ficha con Kotlin en Android |
|---|---|---|---|
| Shazam | Se mostró | No se confirmó la canción solicitada | Título, artista y duración en 3673 ms, sin avance validado |
| Deezer | Se mostró | Artista, duración, referencia de avance y reproductor oficial | Título, artista y duración en 1265 ms, sin avance ni reproductor validados |
| Spotify | Se mostró | Acceso restringido | Acceso restringido en 343 ms |

Las mediciones del teléfono proceden de `newSites107.tsv` y `openmusic108.tsv`. En el PC una consulta inicial de Spotify con otro cliente devolvió etiquetas de audio, pero el lector Kotlin detectó una restricción. El sondeo detuvo la resolución. No se abrió audio real en estas pruebas.

El sondeo de etiquetas de Android (`openfields110.tsv` y `openfields2.tsv`) comprobó que Deezer ofrecía URL HTTPS públicas, pero el audio y el reproductor no correspondían a los hosts y rutas de avance reconocidos. En Shazam la página declaraba un M4A de muestra en el alojamiento de Apple previsto. Coincidía el título, pero no el nombre del artista en el registro del reproductor. El lector admite la terminación M4A dentro del campo explícito de avance y exige correspondencia del artista. Una etiqueta de compartir puede completar un nombre ausente y no reemplaza un intérprete distinto. No se intentó reproducir esas direcciones.

La comprobación de la raíz de Tidal se limitó a una petición HTTPS `HEAD` el 19 de diciembre. Recibió HTTP 403 y terminó sin reintentar ni consultar otras rutas. Las pruebas de sus fichas usaron solo documentos ficticios de texto y no acreditan disponibilidad real.

- `NativeDriveTest` y `NativeOpenMusicTest` pasaron 17 comprobaciones JVM aisladas. Incluyen páginas y conexiones simuladas, variaciones de idioma y URL, avisos de Drive, verificación de identidad y límites del lector de audio. Dos casos de esta serie verifican las rutas de Tidal y la asociación entre el intérprete y la muestra M4A.
- Pasaron las 12 pruebas de `NativeOpenMusicTest`, las siete de `NativeOpenMusicAnghamiTest` y las dos de `OpenMusicAnghamiHostTest` con Robolectric en Android 15 simulado. El caso de vídeo abrió los formatos de 720p desde una única ficha. El caso de avance conservó el reproductor oficial y omitió la descarga.
- Pasaron las 11 pruebas de `NativeOpenMusicCollectionTest` y las tres de `OpenMusicCollectionHostTest` con documentos sintéticos y sin tráfico de red. Las comprobaciones incluyen cuatro proveedores, listas con filas privadas y referencias contradictorias, paginación local, carga bajo demanda, accesibilidad, regreso con el desplazamiento intacto y apertura voluntaria de la ficha oficial. La disponibilidad de listas reales depende del HTML que entregue cada proveedor.
- La primera ejecución Android de `OpenMusicCardTest`, `BrowserTest.catalogAndAliasesMatchTheShortcuts` y el sondeo de fichas completó seis pruebas, cuatro de interfaz, una de catálogo y una de metadatos. La parte de interfaz usa datos sintéticos sin leer cuentas ni el portapapeles.
- La ejecución `cc114` del teléfono superó las seis pruebas de `OpenMusicCardTest`. Las dos últimas comprueban que el navegador conserva las fotos sin ofrecer el fragmento como descarga y que un enlace de Tidal de prueba muestra una ficha informativa sin reproductor ni descarga. Estas seis pruebas no consultan los servicios reales.
- `NativeOpenMusicSampleCheck --public-music-cards` comprueba metadatos de escritorio. `NativeOpenMusicProbeTest` requiere el argumento de instrumentación `openMusicProbe=true` y escribe estados, contadores y tiempos. No se ejecuta en una prueba normal.
- `NativeOpenMusicFieldsProbeTest` requiere `musicFields=true`. Solo cuenta campos de las dos fichas de prueba que habían resultado legibles. Omite Spotify, no abre medios y no registra enlaces, parámetros ni texto del documento.
