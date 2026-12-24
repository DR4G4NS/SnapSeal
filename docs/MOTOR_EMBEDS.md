# Vídeos insertados en publicaciones públicas

`NativeEmbed` trabaja con la dirección elegida por el usuario. Identifica los reproductores publicados en el artículo, delega en los lectores nativos que correspondan y conserva la URL del artículo como origen compartible y como clave para volver a resolverlo antes de descargar. Se excluyen las portadas y las búsquedas.

## Integración

- `NativeEmbed.supports(url)` comprueba localmente dominio, protocolo y forma de la publicación.
- `NativeEmbed.extract(url, restricted, showsPlayers)` lee una vez el artículo con `NativeWeb.text` y entrega un objeto para `Metadata.post`. El despachador usa la ruta `native-embed` o un identificador específico si el artículo declara varias fuentes o una ficha manual. Se respeta el modo restringido de YouTube.
- Si una página pública de reproducción identificada devuelve metadatos sin fuentes, se puede llamar una vez a `showsPlayers` con las direcciones públicas de sus reproductores. La interfaz decide si ofrece abrirlos. El lector no abre el navegador por su cuenta. Un error HTTP, un bloqueo explícito o una respuesta ambigua del proveedor no habilitan este aviso.
- `NativeEmbed.inspect(url, html)` permite comprobar el análisis de un artículo sin red. `NativeEmbed.resolve` admite respuestas de prueba. Los artículos no abren marcos arbitrarios ni encadenan solicitudes al despachador.

### Orden y selección

Se inspeccionan iframes, marcos diferidos, componentes de YouTube y citas sociales explícitas. También se admiten `VideoObject` de JSON-LD, microdatos y metadatos de vídeo de Open Graph y Twitter. Las áreas de anuncios, navegación, comentarios y recomendaciones quedan fuera. Se evita convertir enlaces de texto ordinarios en vídeos.

Un mismo reproductor se identifica por su plataforma y por el ID de publicación. Si el artículo identifica tanto el marco como la página pública de Vidio para el mismo ID se elige esa página declarada. No se prueban direcciones alternativas ni se consulta una API de reproducción privada.

En Vimeo y Twitch se diferencia el tipo de publicación, además del proveedor y su ID. Así un canal de Twitch, un clip y un vídeo a demanda conservan su identidad. Los parámetros del marco como la reproducción automática y el sitio que lo contiene no pasan al enlace sugerido. Las páginas de Vimeo incrustadas solo pueden ofrecer la ficha oficial. Una acción de descarga válida en la propia ficha del vídeo de Vimeo o del clip de Twitch sí puede aportar formatos. Se aplican las comprobaciones de [MOTOR_DIRECTOS.md](MOTOR_DIRECTOS.md).

Se aceptan como máximo ocho reproductores distintos. El orden de los elementos del artículo determina `playlist_index`, con origen en 1. Si un tutorial de una serie carece de formatos, los demás mantienen sus números. Una lista interna de un único reproductor se conserva. Las listas anidadas en páginas con varios reproductores se omiten para impedir que se seleccione otro elemento al resolver de nuevo.

Ante medios directos sin un reproductor externo identificado, se reutiliza `PageMedia.parse` sobre el mismo HTML después de revisar el acceso y quitar elementos ajenos. Las alternativas de cada etiqueta de vídeo o audio se agrupan como formatos. La comprobación de acceso tiene prioridad sobre la recuperación de fuentes y la rama genérica no se reintenta tras una denegación.

El lector de página compara la dirección de publicación declarada en los datos estructurados y descarta las fuentes y los controles de tarjetas relacionadas, barras laterales y filas musicales ajenas. Al detectar una denegación en el elemento elegido, como `controlslist="nodownload"`, acceso de pago o DRM, propaga `ProtectedMedia`. El transporte genérico conserva los códigos HTTP de error en `NativeHttpError`. La ausencia de pistas o un documento incompleto producen una lista vacía.

### Vidio y artículos de Bola

`NativeEmbedVidio` procesa una página pública `/watch/` o `/embed/` por su identificador numérico. El artículo de Bola puede anunciar ambas direcciones en el mismo `VideoObject`. Si coinciden, se consulta una sola vez la ficha declarada. El campo `contentUrl` a veces contiene esa ficha web. El lector la usa para comprobar la identidad y nunca la presenta como fichero multimedia.

Los enlaces explícitos en el único elemento `video` elegido permiten ofrecer alternativas MP4, M4V, WebM, HLS o DASH. Las opciones adicionales de los datos estructurados requieren que el sitio identifique el vídeo y publique la descarga mediante `DownloadAction` o un permiso afirmativo aplicado a la variante en un dominio de Vidio. Se conservan las dimensiones, duración y portada que declare el documento. Cada archivo recibe una clave estable y el vídeo conserva su ID de selección aunque se vuelva a resolver a través del artículo de Bola.

Si la ficha confirma un reproductor público sin archivos, se ofrece su enlace limpio. El nombre del sitio en el título no basta. Los cambios de publicación, las respuestas ambiguas y los códigos 404 o 410 no habilitan esa sugerencia. Los códigos 401, 403 o 451 y las restricciones de acceso producen `ProtectedMedia`. Los errores de conexión y el límite de solicitudes se propagan sin reintentos.

## Cobertura y procedencia

Se contrastaron la lista local `app/catalog/sites_catalog.json` y los tipos de enlace y reproductor de `snaptube-analysis/jadx/sources/com/snaptube/video/videoextractor/impl/` y `snaptube-analysis/jadx/sources/p396o/`. La implementación trabaja con las declaraciones públicas del documento y con los lectores nativos de SnapSeal.

| Origen | Comportamiento | Referencia local |
|---|---|---|
| Bola | Artículos por número y vídeos de Vidio con ID coincidente, sin parámetros promocionales | Entrada 38 y estructura del artículo deportivo de prueba |
| MThai | Noticias numéricas, vídeo insertado en WordPress, marcos diferidos y metadatos | Entrada 35 |
| 4shared | Tutoriales del blog, fuentes de vídeo dentro de `#html5Player` y vista previa pública de audio en `.jsD1PreviewUrl` | `q7a` y `r7a` |
| Funny or Die | Artículos con reproductor explícito o archivo declarado | Entrada 13 |
| Youku, Tudou e iQIYI | Reconocimiento de enlaces de publicación. Solo se consumen fuentes públicas o reproductores declarados, sin API privadas | Entradas 14, 20 y 19 |
| Cima4u | Artículos de vídeo y episodios, servidor elegido, título, portada y reproductor público inequívoco | `C5591f.java` (99–120) |
| JoyMovies | Botones de calidad de películas y episodios, duración en minutos, título y portada | `C5600l.java` (65–136) |
| Filmywap | Botón de la publicación equivalente en JoyMovies, una ficha con el mismo identificador | `C5598j.java` (25–45) |
| Anime FLV | Dos dominios de publicación, listas de enlaces `data-dwn` y lista subtitulada `SUB` en JSON | `C5585c.java` (89–105 y 262–288) |
| JKAnime | Marco indicado en la primera posición de vídeo del episodio | `C5599k.java` (54–94) |
| AnimeYT | Selector visible con enlace literal o índice de una tabla estática declarada en el artículo | `C5587d.java` (35–73) |
| Otras referencias manuales | Fuentes HTML públicas y, si existe, un único enlace directo de archivo reconocido | `hb5` y `f6d` |

Los destinos de reproductor permitidos son YouTube y su dominio de privacidad, Dailymotion, Internet Archive, las instancias admitidas de PeerTube, Vimeo, Twitch, las publicaciones reconocidas por `NativeSocial`, Threads, las canciones públicas descritas en [MOTOR_MUSICA.md](MOTOR_MUSICA.md) y el reproductor público de Vidio. No se usa un marco como pasarela para consultar direcciones arbitrarias.

El catálogo adicional mantiene 45 referencias. De ellas, 24 de acceso manual aportan 25 dominios de coincidencia local por los dos alias de Anime FLV. El punto de partida es una URL HTTPS de publicación elegida expresamente. La presencia de una referencia no acredita que el dominio siga operativo ni que sus archivos sean accesibles. Las doce entradas 18+ se gestionan aparte en [MOTOR_18.md](MOTOR_18.md). Las seis históricas y los tres acortadores carecen de apertura automática desde el catálogo.

El caso de Musical.ly parte de las rutas con identificador numérico de `C5602n.java` y `C5603o.java`. Si el usuario pega un enlace de publicación específico, una URL canónica, una cita explícita o una redirección directa puede identificar una publicación de TikTok. El ID debe coincidir y la ficha de destino debe confirmar el autor y el vídeo mediante un registro individual. Se reutiliza la respuesta de la redirección. No se aceptan una cadena de redirecciones, códigos opacos ni vídeos sugeridos en el HTML. `NativeMusicalTest` comprueba estos casos con documentos locales. La disponibilidad actual de las direcciones históricas sigue sin verificar.

Los controles incluyen permisos de descarga, verificación de edad, sesión obligatoria, pago, bloqueo regional declarado, DRM y esperas explícitas. Las cabeceras de cuenta, las rutas privadas, los redireccionadores de descarga y los parámetros sensibles se excluyen.

En 4shared la URL de `.jsD1PreviewUrl` debe corresponder a una muestra de audio del dominio del proveedor. El título lleva el prefijo «Vista previa · » y el registro incluye `snap_preview=true`. La duración queda sin determinar (`0`) porque `.jsD1Duration` puede describir el archivo completo. La etiqueta se conserva si un reproductor visible repite la misma URL. Una fuente diferente mantiene sus propios datos y no se mezcla con la muestra en la lista de formatos. No se intenta obtener el archivo completo por otra ruta.

En las fichas de 4shared el valor numérico de duración se publica en milisegundos. El texto visible también puede ser un reloj. El lector reconoce la carátula de `#d1_smallCoverImg` dentro del dominio y da prioridad al audio o vídeo de `#html5Player`. Conserva la puntuación del título y solo retira la extensión AVI al final del nombre del vídeo. Las referencias locales son `p396o/q7a.java` y `p396o/r7a.java`.

### Publicaciones y archivos con un identificador propio

**Dailymotion.** El artículo y el enlace directo utilizan la misma validación de ID. Se reconocen las rutas de vídeo, el marco ordinario, los prefijos de idioma, el enlace corto de la plataforma y el marco de su reproductor geográfico. La respuesta pública debe identificar el mismo vídeo. Se distinguen archivos progresivos, audio declarado, manifiestos HLS y DASH, miniaturas y subtítulos VTT. Un directo solo ofrece HLS para reproducir. Las variantes se distinguen por altura, contenedor, protocolo e idioma. El tamaño se presenta solo si hay un valor de archivo declarado. Se revisaron las entradas y los campos de `C5595g.java` del árbol local. La implementación emplea el lector Kotlin propio.

**Internet Archive.** El identificador de la ficha y el nombre original del archivo forman la clave estable de cada pieza. Los derivados se agrupan bajo su original. Se excluyen los archivos privados y sus derivados. Al renovar una descarga se comprueba que su clave aparece una sola vez. Si el archivo cambió de posición, la inspección nueva muestra el orden actual y la tarea ya guardada conserva su índice. Si el archivo desaparece, la tarea no recibe el siguiente de la carpeta. Una ficha directa y un marco con el mismo identificador comparten el lector.

**PeerTube.** Los marcos solo se reconocen en las instancias contempladas por el lector. Una instancia diferente necesita un enlace directo elegido por el usuario con UUID completo. Se comprueban identidad, visibilidad y permiso explícito de descarga. Las fuentes progresivas que ya figuran en los metadatos conservan sus dimensiones y tamaño. Si faltan esas fuentes se admite un único manifiesto HLS declarado. Las emisiones en curso quedan fuera de este lector.

**Threads.** Un marco o una cita con `data-text-post-permalink` debe identificar autor y publicación. Las direcciones equivalentes en los dos dominios de Threads generan una sola lectura. El análisis selecciona esos datos en el documento de la publicación. Los vídeos de un carrusel conservan su posición cuando hay fotos intermedias. Un perfil, un buscador y una cronología no son fuentes para este lector.

**Selección por sitio.** Una página sin publicación reconocida dentro de una red social o de otro lector específico no pasa al primer vídeo del HTML. Así se evita mostrar una recomendación del feed. Los sitios de HTML genérico siguen admitiendo sus fuentes declaradas. Un enlace explícito a un archivo multimedia se comprueba antes de decidir el tipo de página.

### Servidores, episodios y calidades de las fichas manuales

`NativeEmbedManual` comprueba la ruta del artículo, los elementos de acceso y las direcciones canónicas. Un botón oculto, deshabilitado, en un formulario o perteneciente a otra publicación queda fuera. Si existe un elemento multimedia explícito se mantiene su lector habitual. En páginas con botones de descarga y un avance incrustado se prefieren los controles de la publicación. Una lista de servidores alternativos representa una sola obra.

- **Cima4u.** La selección explícita del reproductor tiene prioridad. Si no está marcada se reconoce una fila OK cuyo enlace identifica una publicación pública de ese servicio. En otro caso se exige un único vídeo inequívoco. Se eliminan duplicados por plataforma e identificador. Los números opacos de servidor, las rutas de redirección y los destinos ambiguos quedan sin resolver. El título y el cartel del artículo completan los metadatos ausentes del reproductor.
- **JoyMovies.** En las rutas de película o episodio se admiten hasta 16 botones visibles. Se reconocen archivos del servicio y de su alojamiento declarado en `bp.blogspot.com`. Para agrupar varias calidades deben coincidir el servidor, el nombre y los parámetros de identidad del vídeo salvo la resolución explícita. El orden de los botones nunca determina la calidad. Una única fuente sin altura conserva la etiqueta «Original». Una lista HLS o DASH inequívoca pasa al lector de manifiestos.
- **Filmywap.** El control de la fila principal puede indicar una sola ficha HTTPS de JoyMovies con el mismo título en la ruta y el mismo episodio, cuando corresponda. Se verifica el dominio exacto y se exige una dirección sin consulta ni fragmento. La segunda lectura solo permite esa URL y termina en su tabla de calidades. Se rechazan las redirecciones y las cadenas de páginas o marcos. El origen de la cola y de la acción de compartir sigue siendo el artículo elegido.
- **Anime FLV, JKAnime y AnimeYT.** `NativeEmbedEpisodes` lee declaraciones estáticas acotadas. Admite una lista JSON en el botón de Anime FLV, la tabla `SUB` de una declaración completa de `videos`, el HTML literal de un único iframe en la primera posición de JKAnime y el enlace visible del servidor marcado en AnimeYT. Si el control de AnimeYT solo indica un número, debe existir una tabla completa de direcciones literales en ese mismo documento. Se descartan entradas repetidas y llamadas a la API. Solo se admiten reproductores ya reconocidos o archivos del propio servicio. No se ejecuta JavaScript, no se descodifican campos cifrados ni se prueban servidores sucesivos.

Una pista se guarda con una clave opaca `native-manual-…` de la publicación y la fuente. Se conserva la selección al reordenar las calidades. Si cambia el vídeo o el episodio, se descarta la selección caducada aun cuando exista una opción con el mismo nombre. Los álbumes mantienen sus posiciones originales, incluidas las discontinuidades.

En Djpunjab, atozmp3, Freshmaza y Wap King se reconocen los botones visibles que declaran MP3 del mismo servicio con distintas tasas de bits. Para agruparlos deben coincidir servidor, ruta y parámetros del archivo tras retirar solo la tasa explícita. Una etiqueta incompatible con el enlace, dos canciones distintas o la mezcla de una muestra y la pista completa invalidan la selección. Los controles sin tasa mantienen el lector de enlace único. Estas fichas proceden del catálogo y las pruebas usan HTML sintético. No se ha confirmado la vigencia de sus dominios ni la entrega de un archivo real.

### Calidades de Wix

`NativeWix` reúne las alturas MP4 anunciadas por cada reproductor visible con nombre. Exige que coincidan el `videoId`, la altura y la ruta pública relativa del fichero. Reúne las variantes del mismo vídeo cuando la página repite el reproductor en distintas vistas y evita duplicarlas si Open Graph anuncia una de ellas. Se descartan las rutas ajenas o incongruentes. No se solicitan archivos durante la lectura de las opciones.

En una página de Wix cada vídeo mantiene una clave de publicación estable y un selector de formato por altura. En artículos con varios vídeos se conserva además la posición de cada uno. El reproductor usa `Media.variants`, mientras que el panel de descarga y «Más formatos» leen las opciones de la misma ficha. La cola conserva el selector y la clave de publicación. Si desaparece la calidad elegida o se sustituye el vídeo por otro de la misma altura, la opción original ya no se puede resolver.

### Versiones internacionales

Los accesos de Youku, iQIYI y Tudou corresponden a las filas de origen 14, 19 y 20 del [inventario](../app/catalog/sites_catalog.json). Los enlaces internacionales se contrastaron con las [muestras adicionales](../app/src/androidTest/assets/additional_media.json). En `youku.tv` se reconoce el ID en `/v/v_show/id_…html`. Los signos iguales del identificador pueden aparecer como `%3D`. En `iq.com` se asocian `/short/` y `/play/` por el identificador final del vídeo. La página de Tudou puede llevar un identificador de serie `showid`. En la consulta se conservan el dominio y la publicación elegidos.

`NativeInternational.kt` y `NativeEmbedDocument.kt` comprueban la dirección canónica y la identidad del artículo. Si el editor solo declara una ficha de vídeo, el botón del selector permite abrir el reproductor oficial. La ficha requiere datos del vídeo y una portada del proveedor. Las fuentes directas se limitan a las publicadas en el dominio de la edición. La ronda 272 no confirmó archivos descargables. La ronda 273 usó documentos sintéticos en el móvil y comprobó los tres destinos, el cambio de publicación y la aparición de una restricción.

## Reproductores HTML y subtítulos

Al pegar una página pública general, `PageMedia.kt` conserva la relación entre cada elemento `video` o `audio` y sus fuentes. `NativeHtml.kt` examina hasta 16 declaraciones y abre como máximo dos comprobaciones de archivos en paralelo. Contrasta la cabecera con el tipo y el tamaño. Conserva el ETag fuerte en memoria si la respuesta permite reanudar. Los manifiestos siguen los lectores HLS y DASH. Se puede perder una calidad por un HTTP 404. Una denegación explícita detiene la lectura.

Cada reproductor tiene su propia selección. Los cambios de orden no cambian la identidad de sus calidades. La cola guarda identificadores calculados a partir del conjunto de fuentes. Una marca temporal de caducidad puede renovarse. Si el conjunto cambia, no se elige el vídeo que lo haya sustituido. Los subtítulos WebVTT de `track` se asocian por idioma al vídeo que los declara. Se solicitan después de elegirlos.

En el navegador, `BrowserHtml.kt` solo agrupa fuentes si todas corresponden a un único reproductor visible de una página sin lector especializado. El toque usa las direcciones públicas ya mostradas. Una pulsación larga deja revisar los enlaces. En la ronda 269, `BrowserHtmlDeviceTest` comprobó que la pulsación mostrara 360p y 720p, conservara el subtítulo en español y mantuviera la cola vacía de nuevas tareas. La verificación de archivo fue simulada. La comprobación con MDN usó una página sintética y los archivos MP4 y WebM reales.

## Verificación

El 18 de diciembre de 2026 se leyeron desde el PC los documentos públicos de tres muestras de `app/src/androidTest/assets/public_media.json`. Para 4shared y Bola se ejecutó también el lector Kotlin con los proveedores disponibles en ese momento. El auxiliar opcional `NativeEmbedSampleCheck` solo admite esas dos páginas y exige `--public-articles`. JUnit no lo inicia.

| Artículo | Resultado observado | Límite |
|---|---|---|
| 4shared | Se identificaron dos tutoriales de YouTube | Ningún formato público directo devuelto por el lector de YouTube en esa comprobación |
| Bola | Se identificó un vídeo de Vidio a partir del marco y los datos estructurados | Sin formato directo en el documento público del reproductor |
| MThai | La lectura inicial recibió HTTP 403 | No se reintentó. El análisis de su ruta se validó únicamente con un documento local |

Estas lecturas no abrieron manifiestos ni descargaron pistas de vídeo o audio. Los resultados de motores anteriores que figuran en otros documentos no acreditan el funcionamiento del lector Kotlin. La selección de reproductores para apertura manual se incorporó después de estas lecturas y se verificó sin red. No se realizaron pruebas de red en los dominios manuales, históricos o acortados.

La clase JVM `NativeEmbedTest` pasó 13 pruebas sin red. Cubren las rutas principales y los 25 dominios manuales, duplicados entre marcos y datos estructurados, selección de tutoriales, permisos, protección de acceso incluso con HTTP 200, supresión de recomendaciones, apertura manual condicionada y distinción entre la muestra declarada por 4shared y un audio diferente. Una ejecución anterior de `NativeEmbedTest`, `NativeSocialTest` y `NativeMatureTest` completó 39 pruebas sin errores.

Las pruebas de selección y de acceso se ejecutaron con datos locales. `NativePlayerRouteTest` comprueba las fichas oficiales de Twitch y Vimeo, los marcos sin formatos y la conservación del índice de un clip con descarga autorizada. `NativeWixTest` cubre la elección de cinco calidades entre 360p y 2160p, las fichas repetidas, las rutas incongruentes, la persistencia de la cola y la sustitución de un reproductor dentro de un artículo.

Las dos pruebas de `NativeWixHostTest` pasaron con Robolectric en Android 15 simulado. En el menú de descarga se pulsó «Más formatos», se seleccionó 480p y se comprobó que la selección seguía marcada al volver. En «Calidad de reproducción» se eligió 480p y se verificó que la variante apuntaba al archivo de esa altura. No se inició una transferencia ni una reproducción real.

### Comparación con las muestras de QA144

La medición en Android registró 32 768 bytes TS de Dailymotion y fragmentos MP4 de Threads (20 480 bytes), Internet Archive (30 763) y PeerTube (32 281). Los [enlaces de prueba](../app/src/androidTest/assets/public_media.json) siguen ajustándose a las rutas de esos cuatro lectores. Ahora se comprueban el ID y el servidor de Dailymotion, el enlace de publicación de Threads, la identidad del archivo de Archive y el permiso de descarga de PeerTube. Vevo, Metatube, ICC Cricket y TED conservan la vía HTML genérica.

En Bola, los 17 329 bytes MP4 de QA144 corresponden al modo de compatibilidad. Reconocer el reproductor de Vidio desde Kotlin no acredita la transferencia. La comparación fue una revisión local de rutas y reglas. No se volvieron a medir esos fragmentos con esta revisión.

La [prueba opcional en Android](MOTOR_DIRECTOS.md#comprobación-opcional-en-android) confirmó en QA205 el enlace de Bola a una única publicación de Vidio. QA209 comprobó que el `contentUrl` del artículo correspondía a esa publicación. La ficha del reproductor confirmó el mismo vídeo sin declarar un archivo, un elemento multimedia HTML ni una acción de descarga. En QA209 pasaron los nueve casos locales de `NativeEmbedVidioTest` sobre la ficha sin archivos, las calidades públicas, el rechazo de otras identidades, las barreras de acceso, el enlace del artículo y la renovación de la selección.

### Pruebas locales de proveedores y fichas manuales

En la ejecución local del 20 de diciembre de 2026 se verificaron los ocho casos de `NativeDailyTest`, siete de `NativeArchiveTest`, cinco de `NativePeerTest`, cuatro de `NativeThreadEmbedTest` y tres de `NativeSiteDispatchTest`. Los casos de renumeración cubren la pieza única, el paso a una lista, un cambio de posición y la desaparición de la pieza. Las diez pruebas de `NativeEmbedEpisodesTest` también pasaron. La verificación usa documentos locales y respuestas controladas, sin cuentas ni acceso a los proveedores.

En QA184 pasaron los cinco casos de `NativeSharedTest` sobre portadas, duración y separación entre una muestra de audio y la grabación completa. También pasaron los cinco de `NativeEmbedAudioTest` para botones MP3, tasas de bits, identidad de la pista y controles de acceso, y los seis de `NativeMusicalTest` para el enlace de una publicación histórica con su destino declarado.

La ronda QA162 del 20 de diciembre de 2026 superó los 10 casos de `NativeEmbedManualTest` y los dos de `NativeEmbedManualHostTest` con Robolectric en Android 15 simulado. El panel desplegado permitió elegir 480p, conservarlo al regresar y comprobar la URL resultante sin transferir datos. La prueba de Cima4u verificó que la cola conservara el artículo y excluyera el enlace al servidor.

`NativeEmbedEpisodesTest` usa HTML y respuestas inyectadas para comprobar la selección de episodio, el descarte de scripts dinámicos, la coherencia entre varias direcciones canónicas, los controles de acceso y el único salto permitido entre dos fichas. Se distingue una página reconocida de un archivo disponible. No se consultaron estos dominios ni se descargaron archivos reales al probar estas rutas.

QA204 detectó que ICU en Android 17 rechazaba la llave de cierre literal en el patrón de selección de episodio. Se corrigió el escape de la llave. En QA205 ya se pudo inicializar el lector y completar la comprobación de las páginas públicas en Android.
