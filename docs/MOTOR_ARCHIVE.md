# Internet Archive y pruebas de archivos públicos

## Selección de archivos

`NativeArchive` lee los metadatos públicos del identificador solicitado. Reúne los derivados de cada grabación por su campo `original` y conserva dos claves separadas. La clave de la grabación depende del identificador y del nombre del original. La de cada formato depende del nombre exacto de su archivo. Una nueva entrada puede cambiar el orden visible. Al reanudar, un derivado de nombre distinto que coincida en calidad queda descartado.

Si un original exige inicio de sesión o prohíbe la descarga, sus derivados quedan fuera, incluso a través de archivos intermedios en formatos desconocidos. La prueba cubre el caso en que el documento enumera el original al final.

En los metadatos de la obra, `metadata.licenseurl` puede enlazar una declaración de derechos. El lector distingue la [declaración histórica de dominio público](https://creativecommons.org/licenses/publicdomain/), [CC0](https://creativecommons.org/publicdomain/zero/1.0/) y las rutas reconocidas de [licencias Creative Commons](https://creativecommons.org/cc-licenses/). Solo acepta direcciones completas del dominio exacto, sin parámetros, identificadores de usuario ni fragmentos. Ese reconocimiento no anula las restricciones de la obra ni permite direcciones de licencia del reproductor o de un archivo.

El selector distingue la grabación MP3 original de sus copias a tasa fija. Una tasa numérica de 8 a 320 kbps o una etiqueta explícita como `64Kbps MP3` pueden identificar una copia. Las dos declaraciones deben coincidir si aparecen juntas. Una media calculada con tamaño y duración sirve para ordenar. La etiqueta del original VBR sigue siendo `MP3 · Original`. También se conserva esa opción si falta la duración.

En una publicación de audio, una entrada con formato `Audiobook` y extensión `.m4b` puede ofrecerse como `M4B · Original`. Si tiene su propia identidad, aparece como una entrada aparte. La descarga directa conserva el contenedor y su sufijo. Al activar la escritura de metadatos en preferencias, el archivo original M4B se mantiene intacto para conservar sus capítulos, etiquetas y portada. Este comportamiento corresponde al formato directo. Una conversión solicitada por el usuario genera otro archivo.

Los archivos Ogg con vídeo Theora se identifican por el paquete inicial de la pista, aunque primero aparezca una pista de audio. Conservan `.ogv` y un tipo MIME de vídeo. Para retomar una descarga de Archive que usaba `.ogg.part` se exigen el selector del mismo archivo, una cabecera Theora, un tamaño declarado y un validador fuerte. El servidor tiene que confirmar la entidad, el destino, el rango y el tamaño antes de que se añadan bytes. Si la comprobación falla, la descarga comienza desde el principio.

## Comprobación de las pistas de vídeo

El catálogo puede describir la resolución y la duración de un MP4 sin indicar si contiene audio. `NativeArchiveTracks` comprueba las variantes de una sola grabación con duración declarada de hasta tres minutos o desconocida. Debe haber entre uno y tres archivos MP4, MOV u OGV, como máximo 8 MiB entre todos, y el original debe figurar en la tabla. Las listas, las ediciones de audio y los demás sitios no generan estas solicitudes.

El lector comparte con [los avances de Funny or Die](MOTOR_INTERNACIONAL.md) la inspección de los controladores `vide` y `soun` de la caja `moov`. Si un archivo antepone `mdat`, su longitud declarada puede indicar dónde pedir el índice. Para esa segunda lectura se exige una respuesta parcial, un ETag fuerte, el mismo destino, el tamaño del catálogo y el desplazamiento exacto. En Ogg se comprueban las cabeceras de las pistas iniciales hasta llegar a la primera página ordinaria.

El presupuesto conjunto es de cuatro segundos y cuatro solicitudes de rango. Cada rango permite hasta dos redirecciones del mismo archivo dentro de Internet Archive. Cada comprobación lee hasta 16 KiB para MOV o MP4 y 4 KiB para OGV. La primera petición se hace por separado. Si confirma las pistas y quedan tres solicitudes disponibles, se comprueban hasta dos archivos en paralelo. Queda una solicitud compartida para un índice situado al final. Si la primera comprobación ya necesitó dos lecturas, las demás se realizan en serie dentro del mismo límite.

Se transmite cualquier denegación de acceso y se cancela la consulta paralela ante protección del contenido. Una cabecera incompleta queda como desconocida. La variante sigue disponible sin prometer una conversión ni mostrar `Sin audio` sin evidencia. Un archivo con sonido no presta su pista a una variante silenciosa.

## Obras y permisos

| Muestra | Evidencia y límites |
| --- | --- |
| [The Gettysburg Address](https://librivox.org/the-gettysburg-address-by-abraham-lincoln/) | Discurso de Abraham Lincoln leído por Shurtagal para LibriVox. La ficha enlaza la edición M4B. El [catálogo de Internet Archive](https://archive.org/details/gettysburg_shurtagal_librivox) y sus [metadatos públicos](https://archive.org/metadata/gettysburg_shurtagal_librivox) indican dominio público. LibriVox aclara el [alcance de su declaración en EE. UU.](https://librivox.org/pages/public-domain/) y recomienda comprobar el régimen aplicable en otros países. |
| [Global Wind Speed](https://archive.org/details/wind_speed_climatology) | Animación de NASA, proyecto SSE. Sus [metadatos](https://archive.org/metadata/wind_speed_climatology) declaran `Public Domain`. Se acredita a NASA conforme a su [guía de uso](https://www.nasa.gov/nasa-brand-center/images-and-media/). La agencia no patrocina esta aplicación. |
| [Cuida bem dela](https://www.palcomp3.com.br/ciadavaneira/cuida-bem-dela/) | Versión de Cia da Vaneira. La [guía de Palco MP3](https://www.palcomp3.com.br/blog/baixar-musicas-do-palco-mp3-no-celular/) describe la descarga. La sonda exige `downloadAllowed` afirmativo en el registro del artista y la canción, una única dirección concordante y un archivo completo. Una vista previa no sirve. |
| [HUMAN EYE - CC0 - vsn2](https://vimeo.com/308824489) | Howard Vause, Frome Media Arts. El autor identifica su obra como CC0 e invita a descargarla. Se exige además una copia que la ficha ofrezca públicamente. Vimeo [requiere iniciar sesión para descargar el archivo fuente](https://help.vimeo.com/hc/en-us/articles/12426502581265-How-to-download-a-video-on-Vimeo). La sonda excluye el original de producción, enlaces temporales, manifiestos, marcos y redirecciones. |

Las muestras anteriores del catálogo se conservan. En PC se consultaron páginas y metadatos públicos. No se descargaron archivos audiovisuales para estas comprobaciones. Los enlaces remiten a las fichas de los proveedores y el proyecto no distribuye las obras.

Las fichas originales de Twitch y Bola condujeron a reproductores sin un archivo autorizado para esa publicación. Los permisos del [editor de clips de Twitch](https://help.twitch.tv/s/article/how-to-use-clips) no son una autorización general para los espectadores. El [modo sin conexión de Vidio](https://support.vidio.com/support/solutions/articles/43000060323-bagaimana-cara-mengunduh-tayangan-di-vidio-) está ligado a la aplicación y a una cuenta. Se mantiene la distinción entre reproducción oficial y archivo disponible que describen [los lectores de emisiones](MOTOR_DIRECTOS.md) y [los portales internacionales](MOTOR_INTERNACIONAL.md).

## Verificación

En la ronda 376 pasaron 180 pruebas JVM. Entre ellas se ejecutaron los siete casos de `NativeArchiveTest` y seis de `NativeArchiveQualityTest`. Las respuestas HTTP simuladas comprueban que un M4B sintético con capítulos y etiquetas conserva todos sus bytes con cabeceras `M4B `, `M4A ` e `isom`. También se probaron las claves de trabajos anteriores, un cambio de orden, un derivado sustituido, restricciones heredadas y tasas contradictorias.

La sonda opcional `NativePublisherFilesProbeTest#fixedPublicFiles` requiere wifi sin tarificación y una cola inactiva. El parámetro `publisherFiles` admite estos valores.

| Valor | Alcance |
| --- | --- |
| `archive` | Una lectura de metadatos por obra y comprobación del MP3 de 64 kbps de 803 444 bytes, el M4B de 228 543 bytes y el MP4 de NASA de 42 823 bytes. |
| `archive-reading` | Solo la lectura de LibriVox. |
| `archive-wind` | Solo la animación de NASA. |
| `palco` | Verificación del permiso de la canción y de su cabecera MP3 antes de la transferencia temporal. |
| `archive,palco` | Ambas comprobaciones en una sola ejecución. |
| `vimeo` | Una lectura de la ficha CC0. Si hay un MP4 autorizado y directo, se comprueba su MIME y su tamaño antes de leer el cuerpo. |

La sonda impone 8 MiB por archivo y 45 segundos por comprobación. Usa una carpeta temporal privada que se borra al terminar, incluso ante cancelaciones. No añade trabajos a la cola ni publica en la biblioteca. Cada ejecución vuelve a crear `cache/publisher-files.tsv` con alias fijos, fases, estados y cantidades. El resultado `verified` exige que el archivo se pueda abrir, que las pistas correspondan al plan y que haya muestras con marcas de tiempo. Un resultado `player-only` solo acredita la disponibilidad de una ficha de reproducción.

### Resultados en Android

| Ronda | Publicación | Resultado |
| --- | --- | --- |
| 378 | Cuida bem dela | La [comprobación parcial de la ronda 236](MOTOR_MUSICA.md) se amplió a la transferencia completa. Un MP3 directo, 3 817 128 bytes, una pista de audio y ninguna de vídeo. Android indicó 159,033 s y situó la última muestra en 159,007 s. La ficha anunciaba 159 s. |
| 378 | The Gettysburg Address | El lector confundió la declaración de dominio público del catálogo con una URL de licencia de reproducción. El resultado local `restricted` detuvo la prueba antes de descargar esos archivos y antes de consultar NASA. Se corrigió la distinción y se agregaron pruebas de permisos y dominios engañosos. |
| 378 | HUMAN EYE - CC0 - vsn2 | La sonda indicó `failed` antes de seleccionar un archivo. En esa versión faltaba el dato de la fase y no se pudo atribuir el fallo al transporte o al lector. Se mejoró el diagnóstico de la sonda y se evitó repetir la petición. |
| 379 | The Gettysburg Address | Cuatro opciones entre las dos entradas. El MP3 de 64 kbps midió 803 444 bytes y 100,388 s. El M4B midió 228 543 bytes y 100,522 s. Android leyó una pista de audio sin vídeo en cada uno. El M4B conservó su sufijo y la importación local de prueba lo reconoció como audio. |
| 379 | Global Wind Speed | Tres opciones de vídeo. El MP4 de 42 823 bytes tenía una sola pista de vídeo y ninguna de audio. El plan todavía suponía que incluía sonido. |
| 385 | Global Wind Speed | Se comprobaron las tres variantes en serie en 3 121 ms con tres solicitudes de rango. Las tres carecían de audio. El selector mostró el MP4 sin audio y ofreció cero conversiones. Android verificó sus 42 823 bytes, 12 s y una última muestra a los 11,933 s. |
| 387 | Global Wind Speed | Tras solapar las dos últimas comprobaciones, las tres lecturas tardaron 2 122 ms. Se confirmaron de nuevo tres variantes silenciosas, cero conversiones y el MP4 de 42 823 bytes, 12 s y última muestra a los 11,933 s. |

La fase de lectura de cabeceras tardó 999 ms menos, una reducción del 32 % entre estas dos ejecuciones de la misma muestra. `header_ms` mide desde el inicio de la primera solicitud de cabecera hasta la entrega del documento comprobado. Excluye la lectura inicial del catálogo y la descarga completa del MP4. Se midió una ejecución por versión. La variación de red puede afectar al resultado. El MOV y el OGV solo se comprobaron mediante sus cabeceras.

En la ronda 385 pasaron 67 pruebas JVM del conjunto de Archive, PeerTube, los avances de estudio, el plan de transferencia y la validación de archivos. Incluyó nueve casos en `NativeArchiveQualityTest` y ocho en `NativeArchiveTracksTest`. Los casos sintéticos cubren pistas distintas entre variantes de una misma grabación, índices al final del archivo, cancelación, límites de lectura, protección y cambios de identidad o de versión. En la ronda 387 pasaron 62 pruebas del conjunto seleccionado, incluidas las diez de `NativeArchiveTracksTest`. Las dos nuevas coordinan solicitudes simultáneas y comprueban el límite de dos conexiones activas, el presupuesto compartido y la cancelación cuando una variante responde con HTTP 403.
