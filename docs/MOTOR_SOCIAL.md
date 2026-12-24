# Motor de publicaciones sociales

La ronda 378 de Android confirmó que la primera parte recuperable de Pinterest ocupaba 216 576 bytes. Tras crear un lector nuevo se reutilizaron los 216 576 bytes. La ronda 383 repitió el resultado en una pausa breve dentro del mismo proceso. El archivo de 3 236 861 bytes tenía vídeo y audio y una duración de 57,736 s.

El módulo `NativeSocial` resuelve en Kotlin publicaciones públicas de diez plataformas. El análisis empieza por el identificador de la publicación solicitada. Las recomendaciones, los anuncios y los comentarios se excluyen de la búsqueda de fuentes. El lector utiliza el HTML que entrega el sitio sin cuentas ni cookies y no ejecuta código de la página.

## Contrato con el motor

- `NativeSocial.supports(url)` comprueba localmente el dominio y la ruta de una publicación individual. Excluye portadas, perfiles, búsquedas, acortadores de terceros, direcciones con credenciales y enlaces privados. Reconoce los enlaces para compartir de Instagram y Facebook, `pin.it`, `fb.watch` y los enlaces breves propios de TikTok. Los saltos intermedios deben conservar el código compartido hasta identificar la publicación. Los posteriores deben mantener esa identidad. En Bluesky también se conserva la cuenta.
- `NativeSocial.extract(url, restricted)` usa `NativeWeb.text` con un límite de 4 000 000 bytes y comprueba cada redirección. Solo admite cambios dentro del servicio que conserven la publicación. Los errores HTTP o de transporte se propagan al despachador. El parámetro opcional `restricted` conserva el modo restringido al delegar una inserción pública de YouTube.
- `NativeSocial.parse(url, html)` permite validar en la JVM el mismo analizador con un documento local. Jsoup analiza la estructura. Los objetos JSON se acotan por tamaño, niveles y número de nodos. Los literales que requieren ejecutar expresiones se descartan.
- Una prohibición expresa de descarga, contenido privado, DRM, pago, inicio de sesión obligatorio o una verificación de acceso provoca `ProtectedMedia`. Una vista previa Open Graph no habilita una publicación marcada como privada. Una página sin fuente reconocible devuelve `null`.
- El resultado sigue el contrato de `Metadata.post`. Cada formato directo usa un `format_id` con prefijo `social-`. Las pistas que comparten un manifiesto incrustado añaden un prefijo de grupo `ssm.`. Las filas declaran `url`, `ext` y `protocol` con valor `https` o `m3u8_native`. Las dimensiones, tasa, códec y tamaño solo se informan cuando se declaran. Los enlaces temporales se usan en memoria y sus valores no forman parte del identificador de formato. La descarga debe volver a resolver la publicación y respetar sus restricciones.
- En un carrusel, `entries` contiene únicamente las páginas con vídeo. `playlist_index` empieza en 1 y conserva los números originales aun cuando se intercalen fotos. `playlist_count` indica el tamaño original. Por ejemplo, una secuencia vídeo, foto, vídeo produce los índices 1 y 3. Las imágenes de la publicación conservan su propia posición. Se pueden seleccionar desde el panel de formatos y desde el navegador.

## Enlaces compartidos y recuperación de la cola

Una consulta a `NativeWeb.text` valida cada salto HTTPS antes de abrirlo. La cadena puede contener hasta seis solicitudes, incluida la inicial. Se conserva el servicio. Si la URL original carece de autor y aparece una cuenta de Instagram o TikTok durante un salto, la siguiente dirección debe ser compatible con esa cuenta. Los enlaces de TikTok también deben conservar el tipo de publicación, vídeo o foto.

| Servicio | Enlace de entrada | Cómo se confirma la publicación |
|---|---|---|
| Facebook | `fb.watch`, `m.fb.watch`, `/share/r/`, `/share/v/`, `/share/p/`, `/share/` o `/v/` con código | El mismo ID numérico en `/reel/`, `/watch?v=`, `/video.php?v=` o `/autor/videos/`. Se descartan invitaciones de grupo, parámetros `v` duplicados y discrepancias entre ruta y consulta. |
| Instagram | `/share/`, `/share/reel/`, `/share/reels/`, `/share/p/`, `/share/tv/` o `/share/video/` con código | El código compartido se trata como una referencia opaca. La publicación de destino aporta su propio código en `/p/`, `/reel/`, `/reels/`, `/tv/` o `/video/`. Se excluyen las páginas de audio. |
| TikTok | `vm.tiktok.com`, `vt.tiktok.com`, `/t/` y rutas móviles `/v/ID.html`, `/share/video/ID`, `/i18n/share/video/ID` | Las rutas móviles ya contienen el ID. Solo se aceptan destinos de la misma publicación. |

Los tres servicios pueden devolver el contenido en la propia respuesta del enlace compartido. En ese caso, el documento debe contener en la cabecera un único `link rel="canonical"` y una única etiqueta `og:url`. Las dos direcciones han de ser HTTPS absolutas, públicas y de la misma publicación. Una base alternativa, un refresco HTML, una referencia ambigua o la falta de identificación detienen esa vía. Se analiza el documento recibido una sola vez. No se navega a las direcciones declaradas en el HTML.

Al seleccionar un formato desde un enlace compartido, `socialSelection` asocia `pageSource` con el servicio, el ID resuelto y el tipo de publicación. La clave `native-social-` lleva 16 cifras hexadecimales. Se conserva en `Clip` y en el formato de `Transfer`. La renovación admite una nueva URL temporal del mismo vídeo. Si el enlace apunta a otro vídeo con la misma calidad, la selección ya no coincide. Las entradas directas y las colas antiguas continúan usando `native-social`. Una cola antigua sin huella carece del dato necesario para comprobar retrospectivamente la identidad de un enlace opaco.

Las referencias funcionales de rutas en `com/snaptube/video/videoextractor/impl` son `C5597i.java` (233–255), `InstagramVideoExtractor.java` (106, 139, 160 y 181) y `C5614z.java` (29–35). Los límites de redirección, la comprobación de declaraciones y la clave de la cola son decisiones de SnapSeal.

### Selección de la fuente pública

- Instagram da prioridad al carrusel completo sobre el resumen del primer vídeo y descarta listas de variantes vacías. Acepta el MPD publicado tanto en `video_dash_manifest` como en `dash_info.video_dash_manifest`.
- Facebook examina las fichas del ID solicitado hasta encontrar formatos válidos. Comprueba tanto las variantes del registro principal como las de `videoDeliveryLegacyFields`. Descarta la vista previa de los directos identificados.
- TikTok comprueba el estado de `webapp.video-detail` antes de elegir un vídeo aunque el aviso vaya después del resumen o carezca de ID. Lee las direcciones declaradas como cadena o lista de réplicas y elige una sola por variante.
- Si faltan esas fuentes, se considera un único elemento `video` visible vinculado explícitamente a la publicación por un atributo de ID. La página también debe identificar la publicación. Se descartan recomendaciones, elementos ocultos, vistas previas, direcciones `blob:` y enlaces ajenos a los dominios multimedia permitidos.

### Pruebas reproducibles de enlaces compartidos

Desde la raíz de `SnapSeal-Native` se puede ejecutar la suite en Windows con `.\gradlew.bat :app:testDebugUnitTest --tests "*NativeSocial*Test"`. En sistemas con intérprete de órdenes POSIX se usa `./gradlew` en lugar de `.\gradlew.bat`. Pasaron las 58 pruebas de las siete clases `NativeSocial*Test`. Los casos de `NativeSocialSharingTest` simulan el transporte y las redirecciones. `NativeSocialRecordTest` usa documentos locales para comprobar resúmenes vacíos, restricciones, reproductores y réplicas. El ensayo de cola serializa una selección, renueva el archivo declarado y comprueba el rechazo de un cambio de ID.

En una lectura de escritorio del 21 de diciembre de 2026 en UTC, sin cookies y sin seguir saltos, las dos muestras de Instagram y la de Facebook de `public_media.json` respondieron con HTTP 302. TikTok publicó `itemStruct` con `playAddr`, `downloadAddr` y `bitrateInfo`. Este sondeo comprobó las formas de los datos iniciales. Las pruebas con enlaces compartidos son sintéticas y la disponibilidad de cada fichero se debe verificar por separado.

## Pinterest y la reanudación de HLS

Pinterest puede devolver dos plantillas para el mismo pin. La primera declara los ficheros mediante `initialReduxState.pins` o `PinResource` y `videos.video_list`. La segunda incluye un literal JSON como segundo argumento de `window.__PWS_RELAY_REGISTER_COMPLETED_REQUEST__`. SnapSeal ignora el argumento opaco, comprueba que el literal esté completo y lee exclusivamente la ficha `data.v3GetPinQueryv2.data` de ese documento. Esta lectura local no ejecuta JavaScript, consulta servicios privados ni repite solicitudes.

La segunda plantilla debe identificar la publicación en la página. Además, la ficha debe ser de tipo `Pin` y su `entityId` debe coincidir con el número solicitado. Una restricción explícita detiene la lectura. Se excluyen recomendaciones, anuncios y vistas parciales de carruseles. Las variantes proceden de `videos.videoList` y han de pertenecer a los dominios multimedia del servicio. Se normalizan los nombres para conservar la selección al cambiar de plantilla. Las dimensiones y la duración proceden de los datos de la variante. El nombre `v720P` por sí solo no determina una altura de 720 píxeles.

En ocasiones aparecen dos fichas `Pin` del mismo vídeo. Una de ellas describe un alias adicional, `vHLSV3MOBILE`. En una respuesta pública de 1 488 973 caracteres, el lector de escritorio comprobó que compartía dirección y dimensiones de 1080 × 1920 con `vHLSV4`. La ficha y el manifiesto principal indicaban 57 700 ms. Las fichas juntas produjeron un MP4 y cinco variantes HLS. Se pudieron construir los seis planes de descarga en memoria. El lector solo acepta la ficha duplicada si coinciden las identidades de publicación y vídeo, las direcciones completas, las dimensiones y la duración de las variantes. Si el alias móvil carece de duración, solo se puede identificar con el manifiesto `vHLSV4` de la misma ficha cuando la dirección completa y las dimensiones coinciden. Una duración declarada distinta impide esa equivalencia. Cualquier restricción en una de las fichas detiene ambas.

En escritorio, el lector Kotlin procesó las dos respuestas públicas del pin de `public_media.json` el 21 de diciembre de 2026 en UTC. La plantilla clásica ocupó 1 504 198 bytes y la segunda 1 480 113 bytes. Ambas declararon 57 segundos, un MP4 y un manifiesto HLS. En otra prueba, tres lecturas consecutivas con el transporte y el lector Kotlin devolvieron las plantillas clásica, clásica y compacta. El motor amplió el manifiesto en las tres. Las cinco variantes HLS y el MP4 conservaron los mismos identificadores. En ambas renovaciones se reconstruyeron los seis planes de vídeo con la selección de la lectura anterior. La comprobación terminó antes de transferir segmentos. Se descartaron los documentos y enlaces temporales.

`NativeSocialPinterestTest` cambia de plantilla en ambos sentidos, renueva las consultas de los ficheros y verifica con un manifiesto local que un formato guardado por `Transfer` conserve selector, altura y ruta. Incluye enlaces `pin.it`, un cambio de publicación con las mismas variantes y restricciones de acceso. En el móvil una prueba anterior al cambio falló al renovar la publicación tras recibir 216 576 bytes y la siguiente completó el vídeo sin modificar el lector. El cambio de plantilla reproduce una causa compatible con ese fallo. El primer ensayo carecía de mediciones de la segunda página y no permite atribuirlo de forma concluyente.

La sonda opcional `NativeSocialPinterestProbeTest#publicPinRefresh` requiere el argumento de instrumentación `nativeSocialProbe=Pinterest`. Usa únicamente la entrada del catálogo, lee hasta tres respuestas y sus manifiestos y compara las selecciones sin transferir ficheros ni segmentos. `files/native-pin-probe.tsv` registra tiempos, contadores y resultados de coincidencia. La columna `video_list` cuenta el marcador de la plantilla clásica y `compact_list` indica la presencia de `videoList`. Las columnas `pin_matches` y `media_records` cuentan fichas con identidad y variantes válidas. `same_files` compara las direcciones en memoria. Los contadores siguientes distinguen coincidencias de identidad, tamaño, duración y calidad. `same_duration` conserva la comparación previa con la duración global de la ficha para diagnosticar valores ausentes. Las seis columnas finales indican si el alias declara un tiempo, su valor, el del vídeo y el recuento y extremos de las otras variantes. Los valores de `same_selector`, `same_source` y `plan` tienen sentido después de `SELECTED`. La sonda se detiene ante restricciones o errores de transporte.

### Comprobación de Pinterest en Android

En el ensayo previo, dos páginas con dos fichas coincidían en los identificadores de pin y vídeo, las direcciones, las dimensiones y las calidades. La comparación de duraciones falló en ambas. Una tercera página con la plantilla clásica sí produjo una selección.

La prueba tras la corrección abrió primero la plantilla compacta con dos fichas. En el móvil, el alias `vHLSV3MOBILE` carecía de duración y el contador de duración global de esa ficha valía cero. Las cuatro variantes principales de las dos fichas declaraban 57 700 ms. El lector aceptó la referencia móvil al mismo manifiesto. Después renovó dos veces la selección con la plantilla clásica. Cada renovación conservó el selector, la procedencia y el plan de transferencia.

| Lectura | Plantilla | Red | Análisis local | Vídeos disponibles |
|---|---|---:|---:|---:|
| Inicial | Compacta con dos fichas | 861 ms | 311 ms | 5 HLS y 1 MP4 |
| Primera renovación | Clásica | 700 ms | 190 ms | 5 HLS y 1 MP4 |
| Segunda renovación | Clásica | 698 ms | 145 ms | 5 HLS y 1 MP4 |

En una transferencia independiente, `PublicRoundTripTest` pausó el HLS al recibir un aviso de 40 960 bytes. Otra instancia del motor renovó el enlace y terminó un archivo de 3 236 861 bytes con una pista de audio y una de vídeo. La duración medida fue de 57 736 ms. Al pausar solo constaban 36 bytes en el almacenamiento temporal. La prueba acredita la recuperación de la selección y la entrega del archivo completo. La reutilización de un segmento parcial queda sin demostrar. Estos resultados corresponden al pin público del catálogo y a esas respuestas concretas.

## Manifiestos incluidos en Instagram y Facebook

Algunas páginas devuelven el XML completo de un MPD dentro del JSON de la publicación. `NativeSocialDash` lo entrega al [lector DASH](MOTOR_DASH.md) con un límite de 512 000 caracteres. En este modo se admiten hasta 40 pistas completas en los dominios multimedia de la plataforma. Una pista puede tener índice e inicialización en su propio MP4. El motor descarta los segmentos que requerirían volver a obtener un manifiesto sin dirección pública. Los subtítulos se limitan a WebVTT en esos mismos dominios.

La clave de grupo depende del servicio, de la publicación y de la posición en el carrusel. Al renovar una URL temporal, el selector conserva la referencia a la misma representación. Las opciones progresivas mantienen su audio y no heredan pistas del MPD. Si el documento declara audio pero no ofrece ninguna pista compatible, se descarta el grupo. Una marca de protección impide recurrir al enlace progresivo de esa publicación.

Las referencias de comportamiento son `InstagramVideoExtractor.java` (166, 591, 595 y 818) y `C5597i.java` (270, 272, 431, 494 y 576–588). Los nueve casos de `NativeSocialDashTest` son documentos sintéticos. La prueba de un fragmento real en esos servicios por sí sola no demuestra que esa publicación usara DASH.

### Verificación en el 21121210G

El ensayo de páginas públicas separó lectura, análisis de HTML y opciones seleccionables con el motor Kotlin. La publicación de Instagram ofreció tres vídeos. En el Reel se encontró una variante progresiva y un MPD con seis representaciones de vídeo sin una representación de audio. La tabla dio dos opciones de vídeo. La publicación de Facebook alternó entre una respuesta de 56 035 caracteres sin medios y otra de 273 570 con un MP4 seleccionable. Estos resultados no demuestran la entrega de las pistas separadas de esas publicaciones.

Se ejecutó además SocialDashDeviceTest con páginas y ficheros de prueba en Android. En cada caso se renovaron los enlaces de la misma entrada, se combinaron las dos pistas de 3 000 ms y se verificó un subtítulo. Los casos cubren un Reel, el tercer adjunto de un carrusel y un vídeo de Facebook. La prueba utiliza contenido sintético.

En el contraste de pistas del teléfono, `SocialTrackProbeTest` pidió hasta 65 536 bytes por variante y examinó la cabecera en memoria con `MediaExtractor`. En los tres elementos del carrusel y en el Reel, `has_audio=false` coincidió con las cabeceras sin pista sonora. El selector marca esas opciones **Sin audio** y omite las conversiones. El ajuste de silencio del reproductor es independiente. El MP4 de Facebook declaró pistas de vídeo y audio en la cabecera. Una cabecera incompleta se registra como inconcluyente.

## Carruseles de imágenes y vídeos

`PostPictures` acepta las imágenes publicadas junto a la entrada seleccionada de Instagram, Threads, X, TikTok, Kwai, SnackVideo y Pinterest. Elige la variante de mayor tamaño que se ofrezca explícitamente. Descarta las portadas del vídeo, los avatares, las imágenes de recomendaciones y los enlaces ajenos al servicio. Un post de solo imágenes abre su galería. En una publicación mixta, los vídeos siguen disponibles en el selector y en la cola. La fecha de caducidad de una imagen limita la reutilización del carrusel completo en memoria.

Las referencias bajo `com/snaptube/video/videoextractor/impl` son `C5613y.java` (37, 68–69, 117, 161 y 194), `C5601m.java` (209–212) y `C5607s.java` (532–539). Los enlaces para compartir se contrastaron con `C5605q.java` (20) y `C5597i.java` (233). Los casos de galería de `PostPicturesDeviceTest` usan datos locales y el visor real de Android. Una publicación puede carecer de imágenes disponibles en su HTML público aunque sean visibles después de iniciar sesión.

## Cobertura implementada y referencias

Se revisaron los nombres de servicios, las formas de enlace y las funciones del material de referencia bajo `snaptube-analysis/jadx/sources/`. La tabla cita clases de `com/snaptube/video/videoextractor/impl/` salvo las rutas que empiezan por `p396o/`. Los analizadores de SnapSeal y sus documentos sintéticos se escribieron por separado. Las claves de campo de la tabla corresponden a datos que puede declarar la propia página pública.

| Servicio | Fuentes reconocidas en la página de la publicación | Referencia funcional |
|---|---|---|
| Instagram y Reels | `video_versions`, `video_url`, `video_dash_manifest`, `dash_info.video_dash_manifest`, `carousel_media` y nodos de `edge_sidecar_to_children` con código exacto | `InstagramVideoExtractor` |
| Facebook | Vídeo asociado al identificador de la publicación, variantes progresivas, MPD estático y enlaces HD/SD del reproductor. Las etiquetas HD/SD no se convierten en alturas supuestas | `C5597i` |
| X y Twitter | Datos de la publicación, `mediaDetails`, variantes de `video_info`, enlaces directos de la tarjeta y `twitter:player:stream` | `C5582a0` |
| Bluesky | `VideoObject` dentro de JSON-LD y contenido de vídeo explícito en Open Graph | `p396o/fp0` |
| TikTok | Detalle público de `itemStruct` o `ItemModule`, tamaños y variantes de `bitrateInfo`. Una dirección por conjunto de réplicas | `C5602n`, `C5603o`, `C5614z` |
| Pinterest | Pin exacto en el estado inicial o en `PinResource` o en el literal del documento. Admite `video_list`, `videoList`, historias y carruseles | `C5605q`, `C5606r`, `C5607s` |
| VK | Objeto de vídeo o `playerParams` JSON, reproductor HTML identificado y marco público de YouTube en `vv_inline_video` | `p396o/f5c` |
| Odnoklassniki | Metadatos de la película en `data-options`, variantes de vídeo y HLS en el reproductor | `p396o/lx7` |
| Kwai y SnackVideo | Datos de la publicación por ID o una única URL literal de contenido en el documento inicial con página canónica coincidente | `C5601m` |

Si faltan campos específicos, se aceptan declaraciones JSON-LD u Open Graph solo cuando el documento identifica la publicación y el recurso pertenece a un dominio multimedia admitido de ese servicio. No se realizan consultas a API privadas ni se generan firmas. El módulo no descarga manifiestos ni segmentos y no establece la disponibilidad posterior de la entrega.

## Verificación de escritorio

En la comprobación del 18 de diciembre de 2026 se procesaron las 11 filas aplicables de `app/src/androidTest/assets/public_media.json` en el PC. Se ejecutaron `NativeSocial.extract` y `Metadata.post`. El auxiliar manual `NativeSocialSampleCheck` exige el argumento `--public-html` y acepta nombres de filas adicionales para acotar la operación. Se limita a páginas públicas y no se ejecuta con JUnit. Su salida se limita al servicio, el resultado, la cantidad de formatos y los índices.

| Muestra | HTTPS | HLS | Resultado de la lectura de HTML |
|---|---:|---:|---|
| Instagram | 3 | 0 | Tres vídeos en las posiciones 1, 2 y 3 |
| Instagram Reels | 1 | 0 | Una publicación |
| TikTok | 6 | 0 | Seis direcciones declaradas. La entrega puede rechazarlas |
| Kwai | 1 | 0 | Una fuente literal |
| SnackVideo | 1 | 0 | Una fuente literal |
| Bluesky | 0 | 1 | Manifiesto declarado |
| Pinterest | 1 | 1 | Dos alternativas para el mismo pin |
| Facebook | — | — | Se respetó la restricción de acceso |
| Odnoklassniki | — | — | Se respetó la restricción de acceso |
| X | — | — | Sin fuente de vídeo en el documento inicial |
| VK | — | — | La primera versión notificó `IOException`. La revisión posterior identificó una redirección a inicio de sesión |

Se obtuvieron metadatos en 7 de 11 páginas, con 13 formatos HTTPS y 2 HLS. No se abrieron archivos de vídeo ni manifiestos. Los resultados dependen de la región, del momento y del documento entregado sin sesión. La prueba no acredita reproducción, descarga completa ni disponibilidad actual de esos recursos.

La clase JVM `NativeSocialTest` completó 15 pruebas locales con Kotlin y JUnit sin red. Incluyen las diez plataformas, el paso por `Metadata.post`, la selección de un índice con fotos intercaladas, la estabilidad del identificador tras renovar una dirección, controles de acceso aun en presencia de vistas previas, descarte de dominios ajenos y documentos malformados o excesivos. La comprobación pública anterior se hizo antes del último refuerzo sobre vistas previas. No se repitieron solicitudes a sitios que habían restringido el acceso.

## Revisión de VK y X

La comprobación de Android `all84` había registrado un rechazo de redirección para VK y una publicación sin fuentes en X. La revisión de las páginas públicas en PC permitió distinguir las dos causas.

**VK.** El primer salto HTTP 301 conserva el identificador del vídeo al cambiar de `vk.com` a `vkvideo.ru`. El siguiente HTTP 302 remite al dominio de inicio de sesión. La comprobación terminó al recibir esa dirección, antes de abrirla. El lector reconoce ahora el destino de acceso mediante `ProtectedMedia`. Una publicación pública distinta puede declarar un único reproductor HTML con fuentes de su propio CDN o un marco oficial de YouTube identificado por `vv_inline_video`. Para delegar ese marco se exige la misma publicación canónica, se comprueba que no sea publicidad o contenido relacionado y se mantiene el modo restringido. No se busca otro vídeo cuando falta acceso.

**X.** El documento HTTP 200 de la publicación institucional tenía 15 125 bytes y tres scripts. No contenía el ID del mensaje, `video_info`, un elemento de vídeo ni direcciones de vídeo de la plataforma. Por ello no se acreditó una fuente descargable. El lector admite datos iniciales literales asociados al mensaje, campos públicos `player_hls_url` y `player_stream_url`, y pistas declaradas en el documento. Un enlace terminado en `/video/N` conserva la posición del adjunto. Si falta esa posición no se sustituye por la imagen de portada ni por otro vídeo. Esa lectura estática no ejecuta JavaScript. El [lector de X en Android](MOTOR_X.md) también reconoce el reproductor renderizado de la pestaña y puede resolver un enlace compartido mediante un perfil temporal independiente. Se verificaron dos publicaciones públicas en el móvil, incluida la pausa y reanudación de un vídeo completo.

`NativeSocialPublicTest` añade siete comprobaciones sin red con reconstrucciones ficticias de las rutas de las muestras, incluidos los saltos permitidos y rechazados, las tarjetas, las posiciones de adjuntos y el modo restringido. Pasaron las 22 pruebas de los dos conjuntos sociales y las 46 al ejecutar también las de artículos y categoría 18+.

La sonda opcional `NativeSocialProbeTest#xPublicDocument` requiere el argumento de instrumentación `nativeSocialProbe=X`. Solo acepta la muestra institucional de X ya fijada en `public_media.json`. Emplea el transporte y los controles del lector, sin WebView, sin abrir vídeos ni consultar VK. El informe `files/native-social-probe.tsv` contiene el servicio, el resultado HTTP o categoría de error y contadores de saltos, tiempos de red y análisis, caracteres, apariciones de marcadores y formatos. No incluye texto de la publicación, nombres de cuentas, identificadores, direcciones, cabeceras o cuerpos de respuesta.

### Coste del análisis local

El recorrido de comprobación de permisos conserva las coincidencias exactas para que X, Facebook e Instagram puedan usarlas sin buscar de nuevo en el mismo árbol JSON. Las listas de campos de acceso se preparan una vez. Se mantienen los límites de tamaño y profundidad y se revisan los registros coincidentes incluso si carecen de formatos.

Una medición orientativa en PC con JDK 21 utilizó un documento artificial de 212 690 caracteres con 3 500 objetos auxiliares y un vídeo. Tras 30 lecturas de calentamiento se midieron 41 lecturas sin red. La mediana de bytes asignados por el hilo durante una lectura pasó de unos 8,5 MB a unos 6,8 MB. Es una medida de asignaciones acumuladas en ese ejemplo. La memoria máxima, la latencia de red y el rendimiento en Android requieren medidas independientes.
