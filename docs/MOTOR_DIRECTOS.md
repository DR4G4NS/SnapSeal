# Twitch, Vimeo y Reddit

`NativeBroadcast` obtiene la ficha pública de un vídeo, emisión, clip o publicación y comprueba si el sitio ofrece un archivo para descargar. La página oficial siempre se puede calcular para los enlaces reconocidos, aunque la red falle o el sitio exija una verificación.

## Contrato del lector

| Operación | Resultado |
| --- | --- |
| `supports(url)` | Acepta una URL HTTPS reconocida que identifica una pieza o un canal de Twitch. Excluye portadas, búsquedas, credenciales, enlaces privados y dominios ajenos. |
| `officialPlayer(url)` | Normaliza la ruta localmente. Por sí sola no acredita que exista contenido ni que se pueda abrir. |
| `details(url)` | Lee una vez la página seleccionada. Devuelve datos compatibles con `Metadata`, incluida la página oficial en `webpage_url` y `official_player`. Puede devolver `formats` vacío. |
| `verified(url, page)` | Contrasta la ficha con el proveedor, el ID, el título y los campos de enlace oficial. Solo admite acciones vinculadas al dominio de la publicación. |
| `extract(url)` | Devuelve una ficha solo si hay al menos una opción pública de descarga válida. |
| `inspect(url, html)` | Usa el mismo lector sin acceso a la red. Es el punto de entrada para las pruebas con documentos sintéticos. |

Un enlace sin datos públicos utilizables devuelve `null`. Una respuesta HTTP 401, 403 o 451, una verificación humana, una exigencia de autenticación, una señal DRM o una denegación explícita de descarga producen `ProtectedMedia`. No se debe convertir ese resultado en un intento con otro extractor. Un recurso 404 o 410 se trata como ausente. Los límites de frecuencia y las cancelaciones se propagan.

## Identidad del contenido y permisos

El lector de rutas reconoce enlaces permanentes de Twitch, Vimeo y Reddit, sus variantes de dominio admitidas y las URL públicas de reproducción insertada que identifican la misma pieza. Comprueba el identificador tras las redirecciones y contrasta el enlace canónico, los identificadores del documento y los datos estructurados disponibles. Una ficha puede contener título, autor, descripción, imagen, duración, visitas, fecha y estado de emisión. La presencia de una página de canal por sí sola no implica un directo activo.

Para un enlace pegado o un marco reconocido, el motor procesa la respuesta de `details` una sola vez. Con una ficha verificada y la lista `formats` vacía ofrece abrir la URL oficial limpia por decisión del usuario. Si hay formatos admitidos los entrega al selector. Un 404 o 410, una página genérica o una publicación con identificadores contradictorios no producen una sugerencia de reproductor. La misma comprobación se aplica a los marcos de Vimeo y Twitch descritos en [MOTOR_EMBEDS.md](MOTOR_EMBEDS.md).

| Sitio | Qué ofrece el lector |
| --- | --- |
| Twitch | Páginas públicas de canales, vídeos a demanda y clips. Las emisiones activas y los vídeos a demanda conservan la página oficial. Para un clip se requiere una acción pública de descarga asociada a su identificador. Twitch explica el alcance de las acciones disponibles en su [guía de clips](https://help.twitch.tv/s/article/how-to-use-clips) y sus [ajustes de clips](https://help.twitch.tv/s/article/clips-settings?language=en_US). |
| Vimeo | Fichas por número de vídeo, páginas de canal y de grupo, y reproductores insertados. Solo se admite una descarga ofrecida en la página del vídeo, excluyendo archivos originales, rutas privadas y el reproductor insertado. Vimeo documenta los [permisos de los espectadores](https://help.vimeo.com/hc/en-us/articles/15059498665745-How-to-change-downloading-permissions-on-my-videos) y el [requisito de cuenta para el archivo fuente](https://help.vimeo.com/hc/en-us/articles/12426502581265-How-to-download-a-video-on-Vimeo). |
| Reddit | Enlaces de publicación, de comunidad y de usuario, y enlaces breves que contienen el identificador de publicación. La ficha puede usar los datos del reproductor de la publicación. Se excluyen otras publicaciones, comentarios, enlaces en el texto del usuario y recomendaciones. Una descarga tiene que estar disponible mediante un control o acción de la publicación y apuntar a un archivo del servicio. |

Los documentos se leen como HTML con un límite de 3 000 000 de bytes. Se consultan las etiquetas públicas Open Graph y los datos estructurados JSON-LD. No se ejecuta código del sitio. Las solicitudes no usan cookies, claves de terceros ni credenciales y no consultan configuraciones privadas de reproductores.

Para ofrecer un MP4, M4V o WebM, el lector exige un enlace de descarga en el elemento de esa publicación, una acción `DownloadAction` en su `VideoObject` o un permiso afirmativo de descarga que abarque la variante. Esta última posibilidad se limita a clips de Twitch y fichas de vídeo de Vimeo. El mero hecho de anunciar una fuente, un reproductor o una acción `WatchAction` deja la ficha en modo de reproducción. El lector comprueba el dominio, la extensión y el tipo de archivo. Excluye previsualizaciones, direcciones temporales y enlaces de redirección. No graba emisiones ni convierte manifiestos de reproducción en archivos.

### Selección de la publicación y sus variantes

`NativeBroadcastSchema` lee datos JSON-LD de la página, su artículo y su vídeo principal. Contrasta el identificador del vídeo, la página que lo contiene y sus enlaces de reproducción. Un `DownloadAction` puede declarar varias opciones de entrada. Solo se admite una dirección concreta. Las recomendaciones y las acciones relativas a otra publicación quedan fuera. Si dos descripciones incompatibles identifican la misma pieza, el lector descarta la selección.

En Vimeo, `NativeBroadcastVimeo` admite el objeto literal `playerConfig` y el JSON equivalente si ya vienen en el documento. Comprueba `video.id` y los permisos del vídeo, la solicitud y cada variante. Los campos de título, autor, duración e imagen completan la ficha. Cuando solo hay permiso para descargar un archivo, el lector puede completar su resolución y tamaño usando la misma dirección en `request.files.progressive`. Las demás variantes requieren su propio permiso o uno que se aplique al vídeo entero. No se contacta con direcciones de configuración ni se fabrican enlaces de medios.

Si el documento de Vimeo anuncia un `embedUrl` con una consulta no admitida, el lector puede conservar únicamente la ficha pública cuando coinciden el canónico, `og:url`, `VideoObject.url` y la ruta del marco para ese ID. La consulta del marco queda fuera de la ficha. Se suprimen todas las opciones de descarga aunque el documento incluya enlaces o controles. Se mantienen las comprobaciones de acceso y se descarta la ficha si el vídeo, el dominio o los demás identificadores no coinciden.

`NativeBroadcastFormats` asigna una clave estable a cada archivo en función de la publicación y del enlace HTTPS admitido. Variar el orden de los archivos mantiene las claves. Si una fuente desaparece, su posición anterior en la lista no autoriza a elegir otra.

## Imágenes de Reddit

En `C5609u.java`, líneas 248–255, 316 y 398, aparecen los datos de una publicación y las posiciones de la galería. `NativeBroadcastPage` usa la imagen de la propia entrada o hasta 60 posiciones de su carrusel. Comprueba la identidad de la publicación y acepta únicamente imágenes HTTPS publicadas en `i.redd.it` y `preview.redd.it`. Conserva el tamaño ofrecido. Excluye avatares, miniaturas, material oculto y publicaciones anidadas. `RedditPicturesTest` comprueba esos límites con páginas sintéticas. En la muestra real de Reddit la verificación del sitio impidió confirmar la entrega.

## Comprobación

Las referencias funcionales del catálogo se encuentran en [SITIOS.md](SITIOS.md). En la descompilación se identificaron las rutas de Vimeo y Reddit asociadas a `C5584b0` y `C5609u` bajo `com/snaptube/video/videoextractor/impl`. La primera describe la asignación a `playerConfig` y la distribución de los campos en las líneas 43–52, 75–115 y 122–134. Twitch figura como ampliación de SnapSeal. El lector Kotlin se escribió de forma independiente.

Las muestras proceden de `app/src/androidTest/assets/public_media.json` y `additional_media.json`. En una ejecución de JVM en PC las cinco permitieron calcular su página de origen. Se registraron el estado, la presencia de campos y los recuentos. Los resultados de la red pueden cambiar por región y momento.

| Muestra | Resultado observado |
| --- | --- |
| [Vídeo público de Twitch](https://www.twitch.tv/videos/6528877) | HTTP 200 con título, portada, recuento de visitas y 17 208 segundos de duración. El sitio ofreció reproductor HTML y ninguna acción pública de descarga. |
| [Presentación de Vimeo](https://vimeo.com/76979871) y [Earth Spin Animation](https://vimeo.com/47358226) | HTTP 200 con verificación humana. Se detuvo la resolución aunque la cabecera incluyera datos de portada. |
| [Reddit Recap](https://www.reddit.com/r/recap/comments/zg1hso/reddit_recap_2022_now_available_in_this_universe/) y [Descenso de Perseverance](https://www.reddit.com/r/space/comments/lpx9c7/perseverance_rovers_descent_and_touchdown_on_mars/) | HTTP 200 con formulario de verificación en lugar de la publicación. Se detuvo la resolución sin enviar el formulario. |

Ninguna de estas cinco respuestas permitió comprobar una descarga real. Pasaron 10 de 10 pruebas de `NativeBroadcastTest` con JUnit en una JVM aislada. Usan documentos sintéticos y cubren las opciones autorizadas, las denegaciones, la selección del elemento, las rutas, las respuestas HTTP y la ausencia de permisos. Las seis pruebas adicionales de `NativePlayerRouteTest` comprueban las rutas de usuario con fichas simuladas, enlaces oficiales e insertados, piezas inexistentes, identificadores incoherentes y barreras. No consultan los sitios reales. Se pueden ejecutar desde la raíz de SnapSeal-Native.

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "org.snapseal.nativeapp.NativeBroadcast*Test" --tests "org.snapseal.nativeapp.NativePlayerRouteTest" --tests "org.snapseal.nativeapp.NativeEmbedVidioTest"
```

En QA209 pasaron los diez casos sintéticos de `NativeBroadcastPublicTest` sobre permisos, contenido literal, enlaces de descarga, identidad de destino, agrupación de calidades, directos y errores de transporte. También pasaron los diez casos de `NativeBroadcastTest` y los seis de `NativePlayerRouteTest`.

### Comprobación opcional en Android

`NativeBroadcastProbeTest#publicDeclarations` solo se activa con el argumento `broadcastPublic=true`. Lee una página por muestra fija de Twitch, Vimeo y Bola en `public_media.json`. Puede leer también una única publicación de Vidio cuando el artículo la identifica sin ambigüedad. El argumento adicional `broadcastOnlyVimeo=true` limita la comprobación a Vimeo. El informe `cache/broadcast-public.tsv` conserva únicamente el sitio, el nombre del contador y su valor. La prueba no consulta formatos multimedia, manifiestos ni cuentas.

El 20 de diciembre de 2026, QA205 en Android 17 confirmó las páginas oficiales de Twitch y Vimeo sin controles de descarga ni medios directos. Bola identificó una publicación de Vidio que tampoco declaró una fuente HTML descargable. Los 75 999 bytes TS de Twitch de QA144 corresponden al modo de compatibilidad. En esta comprobación no se midió una transferencia nativa.

QA209 amplió la comprobación de identidad en Android. El contador de textos que mencionan `VideoObject` incluye referencias en scripts. El lector solo acepta objetos estructurados completos y comprueba a qué publicación corresponden.

| Página | Objetos estructurados de vídeo | Identidad confirmada | Archivos expuestos |
| --- | --- | --- | --- |
| Twitch | 1 | Vídeo a demanda solicitado | 0 |
| Vimeo | 1 | La comprobación estricta descartó el objeto | 0 |
| Bola | 1 | Publicación de Vidio vinculada por el artículo | 0 |
| Vidio | 1 | La misma publicación de Vidio | 0 |

Ninguna de las cuatro páginas ofreció un elemento HTML con archivo, un control de descarga, una acción `DownloadAction`, una variante `encoding` ni una configuración literal `playerConfig`. Estos resultados documentan las muestras concretas y pueden variar según el sitio y el momento.

QA210 aisló la diferencia de Vimeo. Los dos enlaces canónicos y el campo de página de `VideoObject` coincidían con el vídeo solicitado. La dirección de reproducción insertada contenía una consulta que el lector rechazó. Esta observación motivó separar la validación de la página pública de la del marco y añadir un caso de regresión local a `NativeBroadcastPublicTest`. En QA212 pasaron los once casos de esa clase, incluido el que comprueba la exclusión de todos los archivos y del propio marco cuando solo se ha podido confirmar la página.

En el teléfono, QA212 confirmó que Vimeo volvió a ofrecer la página pública (`player-only=1`) sin presentar archivos (`formats=0`). Ambos canónicos y la dirección del vídeo coincidieron. El marco con consulta quedó excluido.
