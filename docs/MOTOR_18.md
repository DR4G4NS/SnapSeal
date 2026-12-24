# Motor local para la categoría 18+

`NativeMature` mantiene los doce nombres y dominios ya asociados a esta categoría. La lista por sí sola no carga documentos, archivos ni vistas previas. La resolución solo se inicia al elegir una publicación. La interfaz y la decisión de acceso pertenecen al directorio y al navegador.

## Cómo se resuelve una publicación

1. `maturePost` valida una dirección HTTPS de publicación en los dominios previstos mediante `publicAsset` y `rememberedUrl`. Descarta búsquedas, portadas, perfiles, credenciales y parámetros privados. El identificador debe mantenerse en cada redirección y en los enlaces canónicos del documento. En Erome, un álbum y un vídeo con el mismo identificador se consideran recursos diferentes.
2. `NativeMature.extract` utiliza `NativeWeb.text` únicamente para el HTML seleccionado. No añade cuentas, cookies, datos de sesión ni permisos del navegador. `NativeMature.parse` analiza también documentos locales de prueba. El límite de documento es de 4 000 000 bytes en el transporte.
3. El lector comprueba edad, sesión obligatoria, privacidad, pago, consentimiento requerido, retirada de contenido, CAPTCHA, DRM y prohibiciones explícitas de descarga antes de leer el reproductor. Propaga `ProtectedMedia` ante estas barreras. Una comprobación de edad sigue bloqueando el análisis aunque un estilo la mantenga oculta inicialmente. Un formulario de cuenta opcional dentro de una plantilla oculta no autoriza acceso a ninguna sesión.
4. Se aceptan elementos visibles de vídeo y fuentes diferidas del reproductor, un objeto `VideoObject` inequívoco de JSON-LD o de microdatos de Schema.org y, en su defecto, campos de vídeo de Open Graph. También se reconocen declaraciones de datos concretas de la tabla inferior. Las configuraciones aceptadas contienen objetos o listas JSON literales completos. No se evalúan scripts, no se siguen enlaces a configuraciones remotas ni se consultan API auxiliares.
5. `MatureTracks` comprueba el recurso con `screenAsset`, descarta archivos de instalación, páginas, anuncios, avances, direcciones de sesión o temporales y conserva hasta 24 fuentes por elemento. Las rutas relativas se resuelven contra la página elegida. Se ignoran las bases HTML que cambian el origen y los reproductores ajenos o ambiguos.
6. El lector devuelve `formats` para `Metadata.post`, con protocolo `https` o `m3u8_native`, sin cabeceras de cuenta. Cuando varias fuentes comparten protocolo y altura, el selector incorpora una clave opaca del archivo. Al reordenarlas, la elección sigue apuntando a su archivo. Las etiquetas de calidad se leen sin inventar resoluciones. Ni las miniaturas ni las fotos se incorporan al resultado. Una publicación sin fuente admisible devuelve `null`.

## Funciones por servicio

Todas las filas disponen del lector común de HTML, JSON-LD, microdatos y Open Graph. Las referencias funcionales se encuentran bajo `snaptube-analysis/jadx/sources/com/snaptube/video/videoextractor/impl/` y `snaptube-analysis/jadx/sources/p396o/`. Se contrastaron las rutas, los tipos de elemento y los nombres públicos de campos. La implementación se escribió en Kotlin con documentos sintéticos independientes.

| Servicio | Declaración adicional que reconoce el motor | Referencia local |
|---|---|---|
| Beeg | Publicación numérica y medios ya declarados en el documento, incluidos los objetos `encoding` de vídeo | `C5589e` |
| EPorner | Variantes de altura y `src` en `sources` cuando están insertas en la página | `p396o/k83` |
| Erome | Grupos de álbum, vídeos y audios MP3/M4A con fuentes diferidas y resolución declarada | `C5596h` |
| Pornhub | Variantes de `mediaDefinitions` en datos del reproductor | `C5608t` |
| Redtube | Variantes de `mediaDefinition` o `mediaDefinitions` y avisos de retirada | `C5610v` |
| SpankBang | Mapa literal `stream_data` con alturas o HLS | `C5612x` |
| Thumbzilla | Definiciones multimedia en los datos insertos del reproductor | `p396o/rcb`, `AbstractC5581a` |
| Tube8 | Definiciones multimedia y duración declarada | `p396o/jtb`, `AbstractC5581a` |
| XHamster | Listas de calidad y URL en `xplayerSettings.sources` | `C5586c0` |
| XNXX | Fuentes HTML y campos directos MP4/HLS si el documento los declara | `C5590e0`, `p396o/C6353ql` |
| XVideos | Datos de vídeo por identificador, `mp4_url` y `hls_url` | `C5588d0`, `p396o/e5d` |
| YouPorn | Variantes de `playerVars` o `playervars` con definiciones multimedia | `p396o/g6d`, `AbstractC5581a` |

Para Erome, `playlist_count` conserva el número de grupos del álbum. Cada vídeo o audio mantiene el `playlist_index` original aunque haya imágenes intercaladas o posiciones ocultas. Se excluyen las plantillas y las recomendaciones. Una selección con solo fotos no produce un vídeo. El límite es de 100 grupos y se rechazan las agrupaciones anidadas ambiguas.

La revisión del 19 de diciembre valida las etiquetas canónicas de la página y compara los identificadores y URL de los datos estructurados con la publicación elegida. Si hay varias entidades se conserva una coincidencia inequívoca. Los campos `contentUrl`, `encodingFormat`, `width`, `height`, `name` y `duration` de los microdatos se leen dentro de su propio `itemscope`. Se ignoran los campos de portadas anidadas, las referencias externas `itemref`, los bloques de recomendaciones y los conflictos entre varias direcciones. Esta ampliación del lector de datos públicos usa el mismo criterio de visibilidad que el reproductor HTML.

La revisión del 20 de diciembre vincula los reproductores HTML a los identificadores de su contenedor. Una etiqueta de vídeo dentro de un `VideoObject` de otra publicación se descarta incluso si declara un archivo válido. Se comprueba cada codificación del objeto seleccionado y se omiten las que indican otro ID. Si el único origen es Open Graph, las declaraciones deben coincidir en dirección, tipo y dimensiones. Los campos de carga diferida `data-lazy-src` y `data-file` pasan por los mismos controles que `src`.

En los datos del reproductor se reconocen listas y mapas de fuentes de EPorner y XHamster. Las declaraciones que identifican la publicación tienen prioridad sobre una configuración sin identificador. Dos reproductores distintos que reclamen la misma publicación se consideran ambiguos.

## Detección dentro del navegador

La ronda 290 comprobó las doce rutas de publicación con documentos locales sobre flores. En la ronda 286 el navegador había seleccionado un MP4 de vista previa en vez del elemento principal. En la 288 y la 290, la página entregó un estado de disponibilidad. El lector recibió la misma dirección de publicación que al pegar un enlace. Las doce descartaron la vista previa y detuvieron la acción ante las barreras de acceso y de edad. Se comprobó también la retirada del botón al aparecer metadatos de acceso restringido.

`BrowserManual` requiere una ruta de publicación, rechaza una portada o una identidad canónica contradictoria y excluye las recomendaciones. Puede reconocer un reproductor montado después de la carga, incluso si usa `blob:`, o un vídeo declarado junto a su enlace canónico. El contador representa la publicación. Al pulsar, el lector Kotlin comprueba la respuesta pública y construye la selección de archivos. La página no proporciona a Android la dirección del objeto temporal ni los datos de acceso. No se confirma ninguna barrera.

## Alcance de la validación

En QA184 pasaron los 16 casos existentes de `NativeMatureTest` y los ocho de `NativeMatureSelectionTest`. Estos últimos comprueban la selección de la publicación en los doce dominios, los grupos de álbum ocultos, los metadatos incompatibles, los archivos de igual calidad y las variantes declaradas dentro de otro vídeo. Se usaron documentos ficticios sobre flores y direcciones de ejemplo, sin red ni archivos reales.

`NativeMatureTest` pasó 16 pruebas JVM con Kotlin y JUnit. Se utilizaron rutas sintéticas de los doce dominios y documentos de ejemplo inocuos sobre flores. La comprobación incluyó la selección de un índice mediante `Metadata.post`, los tipos de audio y vídeo, la estabilidad de identificadores, la exclusión de anuncios y páginas ajenas y la precedencia de barreras de edad, acceso o descarga frente a cualquier fuente declarada. También se validó el rechazo de expresiones, configuraciones remotas, documentos excesivos y direcciones privadas. Cuatro pruebas nuevas cubren los doce dominios en microdatos locales, las publicaciones distintas, los ámbitos anidados y las barreras declaradas sobre el HTML.

La prueba JVM no consultó la red. En una comprobación aparte, `ReferenceCatalogTest` en el Android solicitó únicamente las cabeceras HTTPS de las doce portadas mediante HEAD. Recibió diez respuestas 200 y dos redirecciones 301, sin seguirlas. No se consultaron manifiestos ni se descargaron archivos multimedia. Los casos de prueba comprueban el contrato del lector. La disponibilidad de los campos en sitios reales y la reproducción actual quedan sin verificar. Una página que requiera interacción, una cuenta, una verificación, código ejecutable o una fuente no declarada directamente queda fuera de la resolución automática.

En la ronda 337 de SnapSeal 0.3 se repitió el control de las doce portadas en el 21121210G. Diez respondieron 200 y dos devolvieron 301 a otro dominio. No se siguieron los saltos ni se consultaron vídeos. Las filas de la ronda 353 corresponden a los otros 24 servicios manuales de vídeo y música.

En la ronda 441, `NativeSegmentsTest` recorrió en el teléfono los doce lectores. Cada servicio tuvo un documento sintético distinto con la estructura que admite su lector. Se usó la misma secuencia de prueba local, sin conexiones a los servicios ni a una red de distribución. En cada caso el lector encontró la lista HLS, el motor Kotlin transfirió los tres segmentos y FFmpeg generó un MP4 temporal de 12 739 bytes. Android reconoció una pista AVC de 3,032 s y otra AAC de 3,040 s. La cola quedó intacta. Esta prueba acredita el recorrido de los datos simulados. Siguen pendientes las pruebas con publicaciones reales.

La ronda 241 del segundo teléfono confirmó el mismo recuento. Se usaron peticiones HEAD sin cookies ni redirecciones y sin acceder a publicaciones o archivos.
