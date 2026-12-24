# Sitios y navegador de SnapSeal

El catálogo instalado ofrece **42 accesos HTTPS**, **45 fichas de texto** y un acceso local a los estados de WhatsApp. Incluye un registro de las 48 filas de sitios de la APK, sus duplicados y los proveedores adicionales que aparecen en las clases de extracción. Cuando un dominio carece de destino fiable, el directorio conserva el nombre del servicio y permite consultar su estado sin abrirlo.

Los [resultados de 0.3](COBERTURA.md) incluyen una visita por la barra de direcciones a los 42 accesos, publicaciones, formatos, reproducción y archivos de prueba. Los códigos HTTP de las tablas históricas inferiores corresponden a las primeras revisiones del catálogo.

<img src="sitios.png" alt="Directorio de SnapSeal con buscador, categorías y accesos web" width="280">

En la versión 0.3 se revisaron los pictogramas del directorio para distinguir los servicios cuando el nombre ocupa dos líneas. Son dibujos vectoriales del proyecto. Los nombres enlazan al sitio de cada proveedor, entre ellos [Vevo](https://www.vevo.com/), [Youku](https://www.youku.tv/), [iQIYI](https://www.iq.com/), [Tudou](https://www.tudou.com/), [Metatube](https://www.metatube.com/), [Bola](https://www.bola.com/) y [Shazam](https://www.shazam.com/). La captura procede de la prueba de la aplicación en Android.

Al volver a una página, el navegador conserva la dirección, el título y el modo de escritorio de la última pestaña guardada mientras se carga. Si se cierra una segunda ventana, la primera incorpora los cambios sin volver a abrir las pestañas eliminadas. Al llegar a 24 pestañas se puede elegir una existente o cerrar otra para dejar espacio. Las pestañas privadas y los títulos posteriores a la selección de un adjunto quedan fuera del historial automático. La conservación de la cuenta y los límites al terminar un proceso se describen en [sesiones del navegador](MOTOR_X.md#sesiones-normales-y-pruebas-aisladas).

## Cómo usarlo

- En **Más → Sitios web → Ver todos** se puede buscar por nombre, dominio, alias o categoría. Una pulsación abre el sitio y una pulsación larga muestra acciones para pegar un enlace, guardarlo o consultar la guía.
- En una publicación con vídeo, toca **Descargar** en la esquina inferior derecha. Una pulsación prolongada permite revisar las fotos y los vídeos. Si hay varias piezas, el botón muestra su cantidad. Los avisos de accesibilidad indican también cuándo se detecta una sola.
- Para **Shazam, Deezer, Spotify y Anghami**, pega la URL pública de una canción, lista o artista y elige **Ver ficha**. Puedes abrir la página oficial y, si la ficha identifica un avance público de esa canción, pulsar **Escuchar avance**. [Las fichas musicales y Google Drive](MOTOR_FICHAS.md) tienen sus propias reglas de acceso.
- **Tidal** admite pegar enlaces de publicaciones para consultar su información. Se mantiene fuera de las portadas porque la única comprobación de la raíz HTTPS devolvió HTTP 403. No se probó ningún medio del servicio.
- Mantén pulsado **Youku** o **iQIYI** y elige **Versión internacional** para abrir su otra portada oficial. Al tocar el icono directamente se conserva el destino de la referencia original.
- **Más sitios** abre 36 fichas de entrada manual, tres referencias a acortadores y seis servicios históricos. La búsqueda acepta alias, espacios y variantes sin tildes. Las fichas también aparecen en la búsqueda principal a partir de tres caracteres o al reconocer un dominio de la lista.
- En una ficha, usa **Pegar** o escribe un enlace HTTPS público. Elige **Ver formatos** para que lo examine el selector o **Abrir en el navegador** para visitar la página en la pestaña actual. Si llegaste desde una pestaña de incógnito se mantiene el mismo perfil. Consulta las [comprobaciones por ficha](ENLACES.md). Se permite un alojamiento distinto al del nombre elegido. El botón para localizar una alternativa filtra el directorio de sitios activos y espera tu elección.
- **Mis sitios web** permite añadir, editar y eliminar marcadores. El botón de la derecha los fija en **Acceso rápido**. Toca el icono de un marcador o mantén pulsada la fila para seleccionar varios y fijarlos o quitarlos juntos. Si editas la dirección y ya existe otro marcador con esa URL, puedes corregirla antes de guardar.
- Toca **Acceso rápido** en el menú del navegador o el icono de lista del directorio. Desde esta lista puedes abrir sitios, consultar el historial, arrastrar filas, editar un marcador o añadir una dirección. Si ya tenías el marcador puedes fijarlo conservando su título.
- **Editar accesos rápidos** permite cambiar el orden arrastrando las filas o usando las flechas. La cruz quita el acceso y conserva el marcador. Puedes deshacer los cambios y pulsar **Guardar** cuando termines.
- La barra del navegador admite direcciones HTTPS y búsquedas de YouTube. Al escribir al menos dos caracteres ofrece hasta cinco sugerencias locales por nombre o dominio. Se consultan el catálogo y los marcadores, además del historial si está activado. En incógnito solo se consulta el catálogo. Estas sugerencias no envían pulsaciones a servicios de búsqueda. La cruz de una sugerencia del historial permite eliminar esa visita previa confirmación. No afecta a las sugerencias de sitios o marcadores, ni borra una visita posterior a la misma dirección.
- Mantén pulsado **Atrás** o **Adelante** para volver a una página concreta de esta pestaña. Toca el icono de la dirección para ver el sitio, guardar un marcador o abrir otra pestaña. El menú permite buscar dentro de la página, recargar, alternar entre escritorio y móvil, copiar, compartir y abrir con otra aplicación.
- **Nueva pestaña** presenta los accesos rápidos, ocho sitios y accesos al directorio, marcadores, historial y estados de WhatsApp. Una pestaña privada explica lo que se conserva y omite los accesos rápidos personales en su portada y en el directorio.
- Toca el contador inferior para ver las pestañas normales y de incógnito. Puedes buscar por título o dominio en el grupo abierto. La cruz de una pestaña en segundo plano la cierra y mantiene la cuadrícula visible. Mantener pulsada una miniatura permite cerrar las demás de su grupo tras confirmar. Mantener pulsado el contador ofrece crear pestañas o cerrar la actual.
- Si un enlace que pulsas pide otra ventana, la aplicación muestra el dominio y la ruta de destino. **Abrir** crea otra pestaña del mismo grupo, también en incógnito. Se omiten las ventanas automáticas, los diálogos de scripts y las ventanas sin enlace público identificable.
- En un formulario web, **Elegir** abre el selector de Android para fotos o vídeos compatibles. Si el formulario admite varios, puedes elegir hasta diez. Una segunda pantalla muestra el sitio, los nombres, los tipos y los tamaños disponibles. Solo **Adjuntar** da acceso al formulario. Puedes cancelar en cualquiera de los dos pasos.
- Si el sitio responde con un archivo público en lugar de una página, el navegador ofrece **Ver foto** o **Ver formatos**. Para un PDF, un texto o subtítulos TXT, SRT, VTT o LRC con extensión y tipo compatibles, **Abrir con** ofrece el enlace al visor que elijas. El navegador no instala aplicaciones ni abre el visor por su cuenta.
- El botón amarillo ofrece los formatos del enlace actual, los medios detectados, la selección múltiple y las fotos disponibles. Se expande cuando hay varias opciones y se puede plegar con la cruz. Una pulsación prolongada sobre un enlace abre acciones para esa dirección. En una imagen abre el visor de fotos.
- Si el selector de formatos falla, pulsa **Abrir en el navegador**. Reproduce el vídeo o muestra la imagen y toca **Buscar**. También puedes mantener pulsado el botón amarillo o elegir **Buscar vídeos e imágenes** en el menú. **Buscar de nuevo** actualiza la lista sin recargar la página. El reproductor activo tiene prioridad e indica la duración y resolución cuando están disponibles. Puedes reproducir, copiar el enlace o ver los formatos de cada resultado.
- **Fotos de la página** permite seleccionar varias imágenes y descargarlas en la ubicación configurada. Las que no se guardan quedan seleccionadas para reintentarlo. Las fotos ya guardadas en la galería abierta quedan fuera de **Seleccionar todo**. Se admiten JPEG, PNG, WebP, AVIF y GIF que el dispositivo pueda validar. La importación limita cada archivo a 16 MiB.
- **Ver foto** o una pulsación prolongada abre el visor. Si solo hay una imagen, se abre directamente. Desliza para cambiar de foto o usa las flechas. Un toque muestra u oculta los controles. Usa dos dedos o un doble toque para ampliar. Puedes descargar la foto visible y conservar las demás seleccionadas. El botón de compartir ofrece el enlace antes de guardar y el archivo local después. La vista previa es estática y limita el lado largo a 2048 píxeles. La descarga conserva el archivo recibido.
- **Historial** permite buscar, pausar el registro, borrar elementos elegidos o vaciar las visitas. Las visitas se agrupan por día local con encabezados **Hoy**, **Ayer** y fechas anteriores. El menú de cada visita conserva la hora. La marca de selección distingue si se han elegido todas, algunas o ninguna de las páginas visibles. La selección múltiple permite guardar visitas en marcadores y respeta los nombres personalizados de los que ya existían. Al desplazarte por una lista larga aparece **Volver al principio**. Las pestañas normales abiertas y los marcadores se gestionan por separado.

## Fuentes y método

Se usaron la descompilación local de SnapTube 7.69.1.76903401 y las correspondencias de `snaptube-analysis/README.md`. Las rutas siguientes son relativas al directorio que contiene la APK y la copia de SnapSeal.

| Evidencia | Uso |
| --- | --- |
| `snaptube-apktool/assets/full_sites.json` | Los números de la columna Origen corresponden a las 48 filas en orden original. Las filas 28 y 48 son Twitter y las 29 y 39 corresponden a OK. |
| `snaptube-analysis/jadx/sources/com/snaptube/premium/sites/SpeedDialUtil$SpeedDial.java` | Los primeros accesos originales, sus rutas y el acceso a estados de WhatsApp. El código marca Instagram Reels y Twitter como obsoletos. |
| `snaptube-analysis/jadx/sources/p396o/e16.java` | Registro de 41 instancias de extractores, algunas condicionadas por la configuración. Varias comparten proveedor. |
| `.../p396o/f8a.java` (19), `x52.java` (26 y 150), `ypa.java` (15), `ycb.java` (24) | Rutas públicas de Shazam, Deezer, Spotify y Tidal. Las fichas comparten código Kotlin propio y no consumen API privadas. |
| `snaptube-analysis/jadx/sources/com/snaptube/video/videoextractor/impl/` y `.../p396o/` | Los identificadores C55…, C56…, fz0, q7a, etc. remiten a los archivos Java de estas carpetas. |
| `.../com/snaptube/extractor/pluginlib/sites/resources/SiteInjectCode.java`, `.../premium/webview/PluginForIndividualVideoSites.java` | Rutas adicionales y detección de enlaces multimedia. Se implementaron inspecciones locales de la página sin incorporar los scripts de la APK. |
| `.../premium/sites/BookmarkActivity.java`, `SpeedDialFragment.java`, `WebHistoryFragment.java`, `WebHistorySelectFragment.java`, `.../premium/webview/tab/WebTabsActivity.java` | Marcadores, accesos rápidos, historial, selección y grupos de pestañas. |
| `.../premium/sites/adapter/HistoryAdapter.java` (75–88, 119–131), `WebSelectSelectAllViewHolder.java`, `.../premium/sites/BookmarkActivity$f$c.java` y `.../premium/search/SearchSuggestionTextView$e.java` (153–158) | Encabezados por fecha, marca parcial de selección, toque en el icono de marcador y eliminación de sugerencias desde la propia lista. |
| `.../premium/sites/SpeedDialFragment.java` (260–267, 296–307 y 601–625), `speeddial_sites_item.xml` y `speed_dial_menu.xml` | Lista de accesos con filas de 64 dp, historial, edición, reordenación y alta desde la barra. Los iconos y las ilustraciones para listas vacías son propios. |
| `.../premium/sites/BookmarkActivity$d.java`, `BookmarkView.java`, `DragSortListView.java` | Selección múltiple para fijar marcadores en la portada, gestión de accesos y reordenación por arrastre. |
| `snaptube-apktool/res/layout/activity_image_preview.xml`, `fragment_image_preview.xml`, `activity_media_preview.xml` | Referencias de la galería paginada, la ampliación de imagen y los controles de selección. Los datos, gestos y controles se implementaron en Kotlin. |
| `.../premium/fragment/VideoWebViewFragment.java`, `.../mixed_list/view/FABBatchDownload.java`, `.../plugin/extension/nonlifecycle/list/WebVideoListBottomFragment.java` | Acciones del reproductor, botón plegable y selección múltiple. Se desarrollaron controles propios siguiendo `fab_batch_download_layout.xml` y la vista de vídeo web. |
| `.../premium/fragment/VideoWebViewFragment.java` (755–774, 1060–1094 y 2021–2036), `.../premium/views/BaseWebChromeClient.java` (135–137) | Selector de archivos y respuesta individual o múltiple. En SnapSeal se limita a fotos y vídeos elegidos con el selector del sistema. |
| `.../p396o/thc.java` (183, 194), `.../premium/fragment/VideoWebViewFragment.java` (1650–1662 y 2150–2171), `.../p396o/phc.java` (20–22) | Ventanas por gesto explícito, archivos multimedia y propuesta de visor externo para documentos públicos. Se excluye la rama de instalación promocional de la referencia. |
| `snaptube-apktool/res/layout/` | Referencia visual en `card_speed_dials.xml`, `bookmark_item.xml`, `dialog_add_sites.xml`, `fragment_web_history*.xml`, `layout_web_tab*.xml` y `video_webview_layout.xml`. |

Los resultados de red de abajo son peticiones HTTPS públicas desde el PC el 18 de diciembre de 2026 para las 39 entradas originales y el 19 para las tres incorporaciones musicales. Se consultaron cabeceras sin cookies ni seguimiento automático de redirecciones. Cuando se indica GET se comprobó también esa petición. No se navegaron los enlaces cortos, portales para adultos ni dominios históricos de procedencia incierta. Una respuesta de la portada solo confirma cómo respondió ese servidor a ese cliente. La reproducción y la descarga de cada publicación dependen además de la región, los formatos, los derechos de acceso y la disponibilidad del servicio.

Para las 39 entradas originales, la columna Motor indica la familia del extractor encontrado en la copia local de yt-dlp fijada por el proyecto, versión `2026.12.12`, con `--ignore-config --list-extractors`. Hay **29 accesos con familia específica** y **10 con detección genérica**. En ambos casos se puede intentar abrir un enlace multimedia público. Los accesos con origen SnapSeal amplían la lista de la APK. Los tres registros `OpenMusic` identifican el lector Kotlin de fichas, que no genera descargas.

En un recorrido aparte por las 39 portadas originales en el teléfono se detectó contenido en 34, incluida Dailymotion en la repetición. Internet Archive mostró una vista gráfica. Facebook, Odnoklassniki, TED y Mixcloud mostraron texto de identificación. TikTok abrió Explorar y VK abrió VK Video. [La verificación en Android](COBERTURA.md) distingue la respuesta de la portada, el acceso a cada publicación, los formatos anunciados y la entrega efectiva del archivo o de las pistas.

## Accesos del directorio

| Sitio | Origen | Destino HTTPS | Respuesta del PC | Motor | Alcance y límites |
| --- | --- | --- | --- | --- | --- |
| Instagram | 4 + SpeedDial + InstagramVideoExtractor/fz0/ee5 | `www.instagram.com/` | 200 | Instagram | Publicaciones y carretes públicos. El motor marca la extracción por perfil como averiada. |
| Facebook | 26 + SpeedDial + C5597i | `m.facebook.com/` | 200 | Facebook | Vídeos y reels públicos. Puede aparecer una pantalla de inicio de sesión. |
| TikTok | SpeedDial + C5602n/C5603o/C5614z | `www.tiktok.com/explore` | 200 en la raíz anterior | TikTok | La sección Explorar se mostró en el teléfono. El motor marca etiquetas, efectos y sonidos como averiados. |
| YouTube | 1 + SpeedDial + SiteInjectCode | `m.youtube.com/` | 302 → www.youtube.com | Youtube | Vídeos, canales y listas públicas. El servicio puede exigir verificación o limitar formatos. |
| Vimeo | 2 + C5584b0 | `vimeo.com/` | 302 → /watch-home | Vimeo | Vídeos públicos y álbumes. No se suministran contraseñas. |
| SoundCloud | C5611w | `soundcloud.com/` | 200 | Soundcloud | Pistas y listas públicas. Las pistas restringidas pueden ofrecer solo una muestra. |
| Dailymotion | 18 + C5595g | `www.dailymotion.com/` | 200 | Dailymotion | Vídeos y listas públicas. Los derechos territoriales pueden limitar la reproducción. |
| X | 28/48 + SpeedDial + C5582a0 | `x.com/` | 200 | Twitter | [Vídeo en la página, grabaciones y enlaces compartidos](MOTOR_X.md). Se han unificado Twitter y X. |
| Instagram Reels | SpeedDial | `www.instagram.com/reels/` | 200 | Instagram | Acceso heredado marcado como obsoleto en SpeedDial. Se conserva la ruta pública. |
| YouTube Music | SiteInjectCode + SnapSeal | `music.youtube.com/` | 200 | Youtube | Enlaces de pistas y listas públicas. No desbloquea contenido Premium. |
| YouTube Shorts | SiteInjectCode + SnapSeal | `www.youtube.com/shorts/` | 200 | Youtube | Vídeos cortos por enlace propio. La portada del carrusel no representa un vídeo concreto. |
| Threads | C5613y | `www.threads.com/` | 200 | Genérico | Publicaciones públicas con medios visibles. Las referencias privadas no se envían al motor. |
| Kwai | C5601m | `www.kwai.com/` | 200 | Genérico | Enlaces públicos y medios HTML visibles. Algunas páginas solo abren la app oficial. |
| SnackVideo | C5601m | `www.snackvideo.com/` | 200 | Genérico | Comparte el parser C5601m de la referencia. Busca medios públicos en la página. |
| Snapchat | pha/rha | `www.snapchat.com/spotlight` | 200 | SnapchatSpotlight | Admite enlaces de Spotlight. Las conversaciones y las historias privadas quedan fuera. |
| Bluesky | fp0 | `bsky.app/` | 405, GET 200 | Bluesky | Publicaciones públicas con vídeo. Las galerías requieren imágenes visibles. |
| Reddit | C5609u | `www.reddit.com/` | 200 | Reddit | Vídeos y publicaciones públicas. Una comunidad privada puede requerir cuenta. |
| Pinterest | C5605q/C5606r/C5607s | `www.pinterest.com/` | 200 | Pinterest | Pines y colecciones accesibles. La galería detecta imágenes visibles en página. |
| VK | SiteInjectCode + f5c | `vkvideo.ru/` | 418 en vk.com, GET 302 → m.vk.com | VK | El teléfono mostró la portada de VK Video. Las publicaciones públicas dependen del cliente y de la región. |
| Odnoklassniki | 29/39 + lx7 | `ok.ru/` | 200 | Odnoklassniki | Vídeos públicos. Los nombres Odnoklassniki y OK comparten un acceso. |
| Palco MP3 | C5604p | `www.palcomp3.com.br/` | 403 | PalcoMP3 | Artistas, canciones y vídeos. El dominio móvil de la referencia redirige a la web brasileña. El PC recibió 403. |
| Anghami | 31 | `play.anghami.com/explore` | 301 → /home, GET 406 | [Ficha de música](MOTOR_FICHAS.md) | La ruta original redirige a la portada. El PC recibió 406 en la portada. Dos muestras de vídeo y episodio en el teléfono carecían de datos públicos suficientes para mostrar una ficha. |
| Vevo | 15 | `www.vevo.com/` | 301 → www.hq.vevo.com, GET 200 | Vevo | El acceso redirige al portal corporativo. Para extraer se necesita un enlace público de vídeo. |
| Google Drive | GoogleDriveCodec | `drive.google.com/` | 302 → login | GoogleDrive | La portada pide iniciar sesión. El lector comprueba enlaces declarados en el visor público y se detiene al pedir confirmación. |
| 4shared | q7a/r7a | `www.4shared.com/` | 200 | Genérico | Solo medios públicos. Las esperas, cuentas y autorizaciones se respetan. |
| Funny or Die | 13 | `funnyordie.com/` | 200 | Genérico | Accede a artículos con reproductor público y busca vídeos insertados. |
| Youku | 14 | `www.youku.com/` | 200 | Youku | Vídeos y programas disponibles en la región del dispositivo. |
| Metatube | 16 + u07 | `www.metatube.com/` | 200 | Genérico | Busca vídeos y reproductores declarados en la página. |
| iQIYI | 19 | `www.iqiyi.com/` | 200 | Iqiyi | Sitio chino. Las suscripciones y el contenido protegido quedan fuera. |
| Tudou | 20 | `www.tudou.com/` | 200 | Youku | El extractor de Youku reconoce las rutas v_show y video de Tudou. |
| ICC Cricket | 24 | `www.icc-cricket.com/` | 200 | Genérico | Noticias y vídeos visibles. Los derechos de emisión pueden limitar el acceso. |
| Bola | 38 | `www.bola.com/` | 200 | Genérico | Noticias deportivas y vídeos insertados accesibles. |
| MThai | 35 | `mthai.com/` | 200 (antiguo 301) | Genérico | La dirección de vídeo original redirige a la portada. Se abre el portal actual. |
| Twitch | SnapSeal | `www.twitch.tv/` | 405, GET 200 | Twitch | Clips, emisiones y vídeos a demanda públicos según disponibilidad. |
| Bandcamp | SnapSeal | `bandcamp.com/` | 200 | Bandcamp | Pistas y álbumes abiertos por el artista. |
| Internet Archive | SnapSeal | `archive.org/` | 200 | archive.org | Elementos multimedia públicos. Los préstamos y archivos cerrados quedan fuera. |
| TED | SnapSeal | `www.ted.com/` | 200 | Ted | Charlas y listas públicas según el idioma disponible. |
| PeerTube | SnapSeal | `joinpeertube.org/` | 200 | PeerTube | El portal permite descubrir instancias. Pega la URL pública del vídeo de la instancia. |
| Mixcloud | SnapSeal | `www.mixcloud.com/` | 200 | Mixcloud | Programas, listas y perfiles públicos. Puede haber límites territoriales. |
| Shazam | f8a | `www.shazam.com/` | 200 | OpenMusic | Ficha de canción. Si cambia el identificador no se atribuye el avance de otra canción. |
| Deezer | x52 | `www.deezer.com/` | 301 → `/es/`, GET 200 | OpenMusic | Fichas, reproductor oficial y avances declarados de canciones. |
| Spotify | ypa | `open.spotify.com/` | 302 → `/intl-es/`, GET 200 | OpenMusic | Fichas musicales y de programas. El acceso depende de la respuesta pública de la página. |

## Alias de enlaces

La coincidencia se hace por nombre de host completo o límite de subdominio. Se da prioridad a rutas específicas como Reels y Shorts. Los alias se usan para identificar o buscar el proveedor. Nunca sustituyen silenciosamente la dirección que el usuario ha pegado.

El contraste del registro `e16` incluyó las subclases indirectas. `ycb` hereda del lector intermedio `p07` y aporta las rutas de Tidal. Las clases `a6d`, `lj4` y `mj4` gestionan enlaces de otras plataformas, búsquedas o redirecciones. No identifican por sí solas una portada de publicación adicional. El conjunto de dominios de `z77` carecía de un destino verificado para recomendar y quedó fuera de los accesos. Estos dominios no se visitaron.

| Sitio | Alias reconocidos |
| --- | --- |
| Instagram | `instagram.com`, `ig.me`, `cdninstagram.com` |
| Facebook | `facebook.com`, `fb.watch`, `fb.com`, `fbcdn.net` |
| TikTok | `tiktok.com`, `tt.site`, `musical.ly`, `share.musemuse.cn` |
| YouTube | `youtube.com`, `youtu.be`, `youtube-nocookie.com` |
| Vimeo | `player.vimeo.com` |
| SoundCloud | `on.soundcloud.com` |
| Dailymotion | `dailymotion.com`, `dai.ly` |
| X | `twitter.com`, `mobile.twitter.com`, `amp.twimg.com` |
| Instagram Reels | `instagram.com` |
| YouTube Shorts | `youtube.com` |
| Threads | `threads.com`, `threads.net` |
| Kwai | `kwai.com`, `kwai-video.com`, `kwai-pro.com`, `kwaiapps.com` |
| SnackVideo | `snackvideo.com` |
| Snapchat | `snapchat.com`, `lens.snapchat.com`, `click.snapchat.com` |
| Reddit | `reddit.com`, `embed.reddit.com`, `redd.it`, `v.redd.it`, `i.redd.it`, `preview.redd.it` |
| Pinterest | `pinterest.com`, `pin.it` |
| VK | `vk.com`, `vk.ru` |
| Odnoklassniki | `odnoklassniki.ru` |
| Palco MP3 | `palcomp3.com.br`, `palcomp3.com`, `m.palcomp3.com` |
| Anghami | `anghami.com` |
| Vevo | `vevo.com` |
| Google Drive | `docs.google.com`, `drive.usercontent.google.com` |
| 4shared | `4shared.com` |
| Youku | `youku.com`, `youku.tv` |
| Metatube | `metatube.com` |
| iQIYI | `iqiyi.com`, `iq.com` |
| Tudou | `tudou.com` |
| ICC Cricket | `icc-cricket.com` |
| Bola | `bola.com` |
| MThai | `video.mthai.com` |
| Twitch | `twitch.tv` |
| TED | `ted.com` |
| PeerTube | `peertube.tv`, `framatube.org` |
| Mixcloud | `mixcloud.com` |
| Shazam | `shazam.com` |
| Deezer | `deezer.com`, `link.deezer.com` |
| Spotify | `spotify.com`, `spotify.link` |

## Fichas de Más sitios y exclusiones

Las 45 fichas secundarias se presentan sin imágenes, vistas previas ni reproductor. Abrirlas, filtrar y escribir en el campo de dirección son operaciones locales. Solo se lee el portapapeles al tocar **Pegar**. El botón de formatos acepta una dirección pública y rechaza credenciales explícitas, instaladores, enlaces locales y los antiguos destinos históricos o acortados reconocidos, incluidos sus subdominios. Las filas con estado `excluded` quedan fuera de la interfaz y de las búsquedas.

Los alias están en `app/catalog/sites_catalog.json`. Incluyen nombres como «SAPO» y «Vidme», variaciones de escritura y dominios de la referencia para identificación local. No se guardan los códigos de redirección originales. La categoría **18+** reúne doce de las 36 fichas manuales. Tras el aviso, el usuario puede abrir la portada o indicar una publicación. La lista no hace solicitudes por sí sola. Las pruebas del [lector de esta categoría](MOTOR_18.md) usan exclusivamente ejemplos sintéticos neutros.

La disponibilidad de los enlaces aportados por el usuario depende del servicio. Una ficha de referencia tampoco implica que su contenido esté autorizado para descarga.

| Nombre en la referencia | Origen | Estado | Motivo |
| --- | --- | --- | --- |
| FunnyMP4 | 3 | Enlace acortado | El registro solo aporta una redirección corta sin destino verificado. |
| Wapking | 5 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Metacafe | 6 | Histórico | La plataforma original dejó de funcionar en 2021 según la [cronología de Metacafe](https://en.wikipedia.org/wiki/Metacafe). Se sugiere buscar al autor en Vimeo. |
| Pagal Worlds | 7 | Enlace acortado | El registro solo aporta una redirección corta sin destino verificado. |
| Freshmaza | 8 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Yum Video | 9 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Vuclip | 10 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| DailyTube | 11 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| LiveLeak | 12 | Histórico | [Engadget documentó el cierre de 2021](https://www.engadget.com/liveleak-shut-down-gore-videos-145022196.html). Se ofrece localizar YouTube en el directorio. |
| Vine | 17 | Histórico | [La publicación de nuevos vídeos terminó en 2017](https://techcrunch.com/2017/01/17/download-vine-camera/). [X explica los límites del archivo original](https://help.x.com/en/using-x/vine-faqs). Se ofrece YouTube Shorts para buscar publicaciones del autor. |
| SAPO Vídeos | 21 | Histórico | [En 2023 se retiraron los vídeos de usuarios sin acuerdo con SAPO](https://pplware.sapo.pt/internet/sapo-videos-deixara-de-permitir-o-upload-de-novos-videos-a-utilizadores/). La antigua portada devolvió HTTP 410. Se ofrece Dailymotion. |
| Hotsouth | 22 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Mirchifun | 23 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Vid.me | 25 | Histórico | [El servicio cerró en 2017](https://www.engadget.com/2017-12-04-vidme-video-shut-down.html). El antiguo dominio puede haber cambiado de titular. Se ofrece Vimeo. |
| Anime FLV | 27 + C5585c | Entrada manual | C5585c registra dos sufijos de dominio. Sin acceso promovido ni verificación de catálogo. |
| Mp4Mania | 30 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Elanimeonline | 32 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Animalog | 33 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| AnimeQ | 34 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Fresh Videoz | 36 | Enlace acortado | El registro solo aporta una redirección corta sin destino verificado. |
| AnimeYT | 37 + C5587d | Entrada manual | Patrón heredado de episodios. Sin portada verificada. |
| atozmp3 | 40 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Djpunjab | 41 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| tubetamil | 42 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| filmywap | 43 + C5598j | Entrada manual | C5598j también referencia JoyMovies. Sin portada verificada. |
| videoming | 44 | Entrada manual | La referencia solo aporta una antigua dirección HTTP sin verificación de continuidad. |
| Kupee | 45 | Excluido | Promoción ajena al contenido multimedia. |
| Kill Virus | 46 | Excluido | Promoción de utilidades excluida junto con el limpiador. |
| Descuento | 47 | Excluido | Oferta comercial ajena a las descargas. |
| Estados de WhatsApp | SpeedDial | Acción local | Acceso local a imágenes y vídeos de las carpetas que el usuario seleccione, también para Business. |
| Musical.ly | C5602n/C5603o | Histórico | [Musical.ly se integró en TikTok en 2018](https://newsroom.tiktok.com/musical-ly-and?lang=en). El botón muestra TikTok en el directorio, donde el usuario puede localizar una publicación actual. |
| Cima4u | C5591f | Entrada manual | La referencia registra un dominio de emisiones. Sin portada verificada. |
| JKAnime | C5599k | Entrada manual | La referencia registra rutas de episodios. Sin portada verificada. |
| JoyMovies | C5600l | Entrada manual | C5600l y C5598j contienen referencias cruzadas. Sin portada verificada. |
| IndianMoviePro | hb5 | Entrada manual | Aparece como recurso de extracción. Sin portada verificada. |
| YeVideo | f6d | Entrada manual | Referencia de la ruta genérica. Sin portada verificada. |
| YoVideo | f6d | Entrada manual | Referencia de la ruta genérica. Sin portada verificada. |
| XHamster | C5586c0 | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| XVideos | C5588d0/e5d | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Beeg | C5589e | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| XNXX | C5590e0/C6353ql | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Erome | C5596h | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Pornhub | C5608t | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Redtube | C5610v | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| SpankBang | C5612x | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| EPorner | k83 | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| YouPorn | g6d | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Tube8 | jtb | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Thumbzilla | rcb | Entrada manual | Categoría 18+. Apertura manual tras el aviso, sin vista previa ni prueba de contenido real. |
| Mobiuspace | MobiuspaceVideoExtractor | Excluido | Backend del proveedor original. No se envían enlaces ni cookies a sus servidores. |
| SnapTube | xha | Excluido | Dominios propios, enlaces de instalación y redirecciones promocionales de la app original. |

En `MovieTvParseHelper.java` también aparecen seis hosts auxiliares de reproducción o redirección de terceros. No se han incorporado al directorio ni se han probado. Los componentes de anuncios, seguimiento, VPN, instalaciones, limpieza y servicios de configuración remota quedan fuera. El catálogo se distribuye con la aplicación y los iconos vectoriales se dibujan localmente.

## Detección, sesiones y límites

En los sitios con detección de publicaciones, el navegador empieza a observar los cambios en cuanto aparece el documento. Repite la revisión tras la carga y las interacciones. También admite una revisión manual. Busca hasta 32 enlaces de vídeo o audio y 60 fotos en los reproductores HTML, componentes web abiertos, metadatos, datos estructurados y enlaces visibles. Da prioridad a la fuente activa e incluye portadas, fotografías y fondos de figuras de tamaño suficiente. En un marco solo considera la dirección pública del reproductor, si corresponde a un servicio reconocido. Por ejemplo, en una noticia de Bola puede ofrecer la dirección del reproductor de Vidio.

En [X](MOTOR_X.md), Instagram, Facebook, TikTok, Threads, Bluesky, Dailymotion, Vimeo, YouTube y Twitch se agrupan los avisos de cambio de ruta, de reproductor o de formulario para volver a comprobar el documento. En un feed, el contador requiere que el enlace se pueda asociar al artículo del vídeo. Un reproductor con una dirección `blob:` puede identificar la publicación. Para pedir los formatos se usa su enlace público. Si el sitio retrasa el reproductor, la flecha permite consultar el enlace de la publicación abierta sin seleccionar vídeos de otras entradas. Una pulsación prolongada abre la revisión de medios y fotos.

En la ronda 213 se abrieron seis publicaciones en perfiles vacíos del navegador de SnapSeal. Instagram, Facebook, Reels y Bluesky mostraron el contador automático. Dailymotion y Threads permitieron abrir los formatos con el enlace de la publicación. En esos dos casos se esperaron 4,5 s antes de pulsar de forma manual. La flecha estaba disponible desde los 633 y 612 ms respectivamente. En los seis casos se comprobó el botón de descarga habilitado y la opción de cambiar el nombre. No se añadió ninguna tarea. La columna `detected_ms` recoge el momento de la pulsación y `formats_ms` el de la aparición de ambos controles, medidos desde el inicio de la prueba.

La ronda 221 amplió la prueba a 14 servicios. Kwai, SnackVideo, Snapchat y Pinterest dieron formatos con contador. En la ronda 223 se reconocieron también las declaraciones de vídeo o audio anteriores a la reproducción en Metatube, ICC Cricket, Bola, Bandcamp, Internet Archive y TED. Mixcloud y PeerTube abrieron el panel mediante la pulsación manual sobre el enlace. La ronda 226 confirmó el contador de Twitch tras reconocer la redirección con `desktop-redirect=true`. En Palco MP3 el primer enlace abandonaba la canción. Con una [segunda pista](MOTOR_MUSICA.md#segunda-canción-en-el-21121210g), el panel se abrió primero por el enlace y luego con el contador automático.

La ronda 244 añadió SoundCloud, VK y Odnoklassniki. SoundCloud mostró contador de audio y al pulsar llegó al aviso de reintento. Odnoklassniki llegó al mismo aviso por el enlace. En VK se detuvo la inspección. La etiqueta `blocked` no identifica por sí misma la causa. No se observó el selector de calidad en esas tres visitas.

En la ronda 245 Dailymotion señaló su reproductor antes de que se crease un elemento de vídeo y abrió los formatos a los 5 041 ms. La 246 fue de solo lectura. En la 247 PeerTube y Mixcloud llegaron a los formatos con contador a los 3 023 y 4 667 ms. En PeerTube se coteja el UUID de la ruta con el identificador corto mediante el alfabeto de Flickr en base 58. Se comprueban la URL canónica, los datos Open Graph y el reproductor. Véanse [los campos de VideoDetails](https://docs.joinpeertube.org/api-rest-reference/api/models/videodetails.html) y [la codificación de identificadores cortos](https://github.com/oculus42/short-uuid).

Threads añadió una consulta a la dirección inicial. La identificación de la publicación se conserva tras ese cambio. Si el reproductor aún no está en pantalla, el navegador coteja la publicación, el autor y la declaración de vídeo del documento. La ronda 249 registró la flecha a los 888 ms y el contador al pulsar a los 3 096 ms. Se confirmó el selector a los 4 682 ms. En los documentos de prueba de Android, una identidad diferente o una marca de acceso restringido impiden el reconocimiento.

Hasta la ronda 249, `BrowserPostWindowTest` abrió un panel de formatos **con contador automático en 20 de 23 servicios** al menos una vez. Es un acumulado de versiones y muestras distintas. Se usó la edición con compatibilidad y se verificó la interfaz antes de encolar. Los [ensayos específicos de X](MOTOR_X.md) y las [comprobaciones de transferencia](COBERTURA.md) se ejecutaron por separado.

Con documentos locales en el WebView de Android también se comprobó la asociación del reproductor con la ruta de YouTube Music, MP3 de 4shared, MThai, Funny or Die, Youku, Tudou e iQIYI. La prueba requiere conservar el enlace del artículo y rechazar una pantalla posterior que pida iniciar sesión.

La ronda 263 recorrió los 42 accesos en WebView de Android con documentos sintéticos y la red del navegador deshabilitada. Se comprobaron el enlace y la acción de cada ficha. En 33 páginas de vídeo, incluida X, y cinco de audio apareció **Descargar**. Anghami, Shazam, Deezer y Spotify mostraron **Ver ficha**. La cola se conservó. Una sola pieza lleva el texto de la acción. El contador que mencionan las rondas anteriores se comprueba también mediante la descripción de accesibilidad.

En Google Drive se distingue un visor individual de una carpeta, una pantalla de confirmación o un enlace con credenciales. En Vevo, MThai, el blog de 4shared y Funny or Die se comprueba el artículo que declara un reproductor insertado. Los enlaces internacionales de Youku e iQIYI y las variantes de Tudou que codifican el signo igual se validan mediante el identificador de la publicación. Las consultas de escritorio solo confirmaron los reproductores oficiales de Youku e iQIYI. Tudou devolvió una restricción.

En otras páginas públicas, si un solo reproductor HTML ofrece varias calidades o una pista WebVTT, **Descargar** puede abrir directamente el selector de esa pieza. Una pulsación prolongada mantiene la revisión de enlaces individuales. [Cómo se agrupan esas fuentes](MOTOR_EMBEDS.md#reproductores-html-y-subtítulos).

La interfaz de mensajes de WebView se restringe a orígenes HTTPS conocidos. Solo acepta avisos de la ventana principal y no puede elegir un archivo o iniciar descargas. SnapSeal no exporta cookies ni credenciales del navegador al motor. En X, tras una acción explícita, la página puede identificar un manifiesto que su reproductor ya cargó. El lector comprueba el dominio, la identidad y los parámetros. Se omiten esquemas locales y direcciones con credenciales reconocibles. Si la página principal devuelve un error HTTP se mantiene la respuesta del sitio. La revisión se detiene ante una contraseña visible, protección del reproductor, la indicación `nodownload` o una declaración reconocida de acceso de pago. Una detección no garantiza que el servicio entregue los archivos sin una sesión.

En las publicaciones reconocidas de Shazam, Deezer, Spotify, Tidal y Anghami, el panel de la página ofrece **Ver ficha** y mantiene el acceso a las fotos. Los candidatos de audio y vídeo del reproductor no se convierten en opciones de transferencia del tema musical.

El historial local mantiene hasta 250 URL distintas. Las pestañas normales se restauran por título y dirección. Las miniaturas y la pila de navegación solo se mantienen en memoria durante la sesión. Las direcciones de autenticación reconocidas, los fragmentos y parámetros de sesión habituales se excluyen del guardado automático. Las reglas son conservadoras y no pueden reconocer todos los formatos de URL que usa cada servicio.

Las pestañas de incógnito requieren compatibilidad con perfiles separados de Android WebView. Cuando no existe, SnapSeal informa de la limitación. Se omiten el historial, las miniaturas y la restauración de las pestañas de incógnito. Las vistas previas de fotos privadas no se añaden a la caché común de ilustraciones. Al cerrar el último acceso privado se solicita la eliminación del perfil. Los perfiles huérfanos se vuelven a limpiar al iniciar el navegador. Las descargas, los marcadores guardados a propósito y los enlaces compartidos con otra aplicación pueden permanecer. Los sitios y operadores de red siguen viendo las conexiones.

**Archivos y formularios.** El selector de fotos de Android y su alternativa de documentos conceden acceso solo a los archivos elegidos. SnapSeal no solicita permisos de cámara, micrófono ni lectura general, no conserva un permiso de carpeta y no registra los nombres elegidos en un catálogo. El navegador rechaza los URI de árbol, rutas locales, archivos de proveedores internos de SnapSeal, resultados sin permiso de lectura y tipos distintos a los que acepta el formulario. Cambiar de documento, cerrar la pestaña o cancelar invalida la operación. Tras adjuntar, se desactivan las miniaturas y el guardado del estado del formulario en esa pestaña. La página y el contenido que integra pueden leer y conservar los archivos y sus metadatos en cuanto confirmas, incluso en incógnito. WebView identifica la página superior y no comunica de forma independiente el origen del formulario incrustado.

**Archivos directos.** La excepción para una dirección escrita o seleccionada solo sirve una vez para la URL HTTPS pública exacta y se invalida al cambiar de dirección, terminar la navegación o detectar un error. Los documentos se abren por enlace, sin descargar una copia en SnapSeal ni entregar cookies al visor externo. El nombre de la cabecera de descarga no se toma como una ruta de archivo. Si el servidor declara otro tipo, devuelve una página de autenticación o deniega el acceso, la descarga puede quedar fuera del alcance del navegador.

## Muestras de extracción

La matriz `app/src/androidTest/assets/public_media.json` incluye **39 enlaces públicos de prueba**, uno por cada acceso original y en el mismo orden que el directorio. Los tres accesos añadidos tienen sus propias muestras en `app/src/androidTest/assets/open_music.json`. Los resultados de sus [fichas musicales](MOTOR_FICHAS.md) quedan fuera del recuento histórico de formatos y reproducciones.

El 18 de diciembre de 2026 se probaron desde el PC en modo `--ignore-config --simulate --skip-download --no-cache-dir --no-playlist --playlist-end 1`. **26 muestras devolvieron metadatos** y **13 se detuvieron por limitaciones del extractor o del servicio**. No se aportaron credenciales ni se guardaron archivos multimedia. Estos resultados corresponden al motor de línea de comandos en el PC. La lectura de datos de la página por SnapSeal y la reproducción en el dispositivo se comprueban por separado.

| Resultado de la consulta | Muestras | Qué se verificó |
| --- | ---: | --- |
| Extractor de la plataforma | 21 | Se obtuvo información de una publicación, evento, archivo o pista de esa plataforma. |
| Extractor genérico | 1 | ICC Cricket publicó información multimedia que el motor pudo interpretar. |
| Reproductor de otra plataforma | 4 | 4shared, MThai y VK se resolvieron en YouTube. Bola utiliza un reproductor de Vidio. Las pruebas de estas cuatro páginas dejan sin comprobar los archivos nativos de los sitios que las publican. |
| Sin metadatos en el motor del PC | 13 | Incluye restricciones de acceso, formatos no admitidos y reproductores insertados sin respuesta válida. Metatube remite a Dailymotion. Threads sirve los datos del vídeo en el HTML, aunque el motor genérico rechazó el enlace. |

La tabla enlaza las fichas públicas. Los nombres de archivo de Python identifican las pruebas de `yt_dlp/extractor/` del motor local. El ejemplo de Blender de `shorts.html` estaba en los recursos de prueba locales. Se eliminaron parámetros de seguimiento de los enlaces. El catálogo de accesos y esta matriz tienen usos distintos. La aplicación de producción no incluye las muestras de instrumentación.

| Acceso | Ficha pública u origen | Resultado en PC | Muestra o motivo |
| --- | --- | --- | --- |
| Instagram | [`instagram.py`](https://www.instagram.com/p/BQ0eAlwhDrw/) | Metadatos | Publicación múltiple de la cuenta de Instagram |
| Facebook | [`facebook.py`](https://www.facebook.com/gov.sg/videos/10154383743583686/) | Metadatos | Vídeo de información pública de gov.sg |
| TikTok | [@tiktok](https://www.tiktok.com/@tiktok/video/7553297053145681183) | Metadatos | [Change Makers 2025](https://newsroom.tiktok.com/tiktok-change-makers-2025?lang=ja-JP). El PC detectó 12 formatos de vídeo y audio. El teléfono encontró cuatro de vídeo y uno de audio, pero el servidor devolvió HTTP 403 al entregar el medio. No se pudo reproducir. |
| YouTube | [`youtube/_video.py`](https://www.youtube.com/watch?v=YE7VzlLtp-4) | Metadatos | Big Buck Bunny, de Blender |
| Vimeo | [Vimeo oficial](https://vimeo.com/76979871) | Cuenta solicitada | Presentación del reproductor de Vimeo. Se obtuvo la ficha pública y se detuvo la extracción cuando el motor requirió cuenta. |
| SoundCloud | [`soundcloud.py`](https://soundcloud.com/giovannisarani/mezzo-valzer) | Metadatos | Mezzo Valzer, de Giovanni Sarani |
| Dailymotion | [`dailymotion.py`](https://www.dailymotion.com/video/x5kesuj) | Metadatos | Reseña de cine de Deadline |
| X | [`twitter.py`](https://x.com/SpaceX/status/2077785645645209727) | Metadatos | Prueba de vuelo de SpaceX, resuelta como una emisión |
| Instagram Reels | [`instagram.py`](https://www.instagram.com/reel/Chunk8-jurw/) | Metadatos | Reel de la cuenta de Instagram |
| YouTube Music | [`youtube/_video.py`](https://music.youtube.com/watch?v=DbCvuSGfR3Y) | Metadatos | Ficha del tema Back Around |
| YouTube Shorts | [`shorts.html`](https://www.youtube.com/shorts/cA0oLmJiEZA) | Metadatos | Simulación de un circuito de canicas en Blender |
| Threads | [Vídeo de la cuenta oficial de Threads](https://www.threads.com/@threads/post/DhGO_xADtWU/) | URL no admitida por yt-dlp | La página pública devolvió HTTP 200. La publicación original de la cuenta verificada contiene tres variantes de vídeo a 720 × 1280 en los datos públicos de la página. |
| Kwai | [Kwai Brasil Oficial](https://www.kwai.com/@KwaiBrasilOficial/video/5253880552435825408) | Extractor genérico sin soporte | Kwai Chef de Navidad, episodio con el Instituto Rio Grandense. El sitio muestra el clip, pero el motor genérico no reconoce la URL. |
| SnackVideo | [SnackVideo Official](https://www.snackvideo.com/%40snackvideoofficial/video/5200118821521811369) | Extractor genérico sin soporte | Vídeo oficial sobre la actualización de la aplicación. No se obtuvo un formato desde el enlace. |
| Snapchat | [NASA en Spotlight](https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEniNoMPwAAYeG9xcGd0ZWd3AZ14BVv0AZ14BQkrAAAAAQ) | HTTP 403 | Momento del sobrevuelo lunar publicado por NASA. Su ficha pública tiene un reproductor. La extracción automática recibió una denegación. |
| Bluesky | [`bluesky.py`](https://bsky.app/profile/bsky.app/post/3l3vgf77uco2g) | Metadatos | Presentación del soporte de vídeo de Bluesky |
| Reddit | [Reddit Recap](https://www.reddit.com/r/recap/comments/zg1hso/reddit_recap_2022_now_available_in_this_universe/) | Sin metadatos | Anuncio público de Reddit Recap 2022. El motor de Reddit ha solicitado autenticación en las comprobaciones del PC. |
| Pinterest | [`pinterest.py`](https://www.pinterest.com/pin/664281013778109217/) | Metadatos | Origami |
| VK | [`vk.py`](https://vk.com/video276849682_170681728) | Metadatos de YouTube | Entrega de un reconocimiento a una fundación, resuelta en YouTube. |
| Odnoklassniki | [`odnoklassniki.py`](https://ok.ru/videoembed/9178551814752) | Metadatos | Recopilación musical pública |
| Palco MP3 | [`palcomp3.py`](https://www.palcomp3.com.br/maiaraemaraisaoficial/nossas-composicoes-cuida-bem-dela/) | Metadatos | Ficha de la pista Cuida bem dela |
| Anghami | [Top Music Videos](https://play.anghami.com/video/1307374051) | Sin metadatos | Clip oficial de Joseph Attieh listado por Anghami. El PC recibió 406 al consultar la página. |
| Vevo | [Vevo 101](https://www.hq.vevo.com/vevo-101) | Extractor genérico sin soporte | El portal de Vevo muestra un vídeo de presentación propio. Las antiguas URL de canciones redirigen al portal corporativo. |
| Google Drive | [`googledrive.py`](https://drive.google.com/file/d/0ByeS4oOUV-49Zzh4R1J6R09zazQ/view) | Metadatos | Archivo público de prueba Big Buck Bunny |
| 4shared | [Blog oficial de 4shared](https://blog.4shared.com/about/) | Metadatos de YouTube | La página institucional incluye tutoriales de YouTube. La prueba acredita el reproductor insertado, no la descarga de archivos alojados en 4shared. |
| Funny or Die | [Funny Or Die](https://funnyordie.com/studio/digital/loosely-translated/) | HTTP 403 | Promocional oficial de Loosely Translated. La ficha es pública y la extracción recibió 403. |
| Youku | [Youku](https://v.youku.com/v_show/id_XNTg1Mzk2NzcxNg==.html) | Sin metadatos | Segmento de divulgación sobre experimentos en el espacio. La página ofrecía datos de vídeo públicos. |
| Metatube | [Metatube](https://www.metatube.com/en/videos/546765/This-frogs-decorates-Christmas-tree/) | Vídeo insertado no encontrado | Ficha pública del vídeo de ranas navideñas que figura en la prueba de Dailymotion. El vídeo externo no estaba disponible para el motor. |
| iQIYI | [iQIYI](https://www.iqiyi.com/v_23zebd84g9w.html) | Sin metadatos | Noticia sobre una visita a la estación espacial. El sitio ofrecía el reproductor web. |
| Tudou | [Tudou](https://play.tudou.com/v_show/id_XNTIwMzUwNTIyNA==.html) | Sin metadatos | Noticia sobre una torre de transmisión eléctrica de 385 metros en Jiangsu. El enlace identifica un vídeo de Youku. |
| ICC Cricket | [ICC](https://www.icc-cricket.com/videos/australia-break-india-s-unbeaten-streak-to-lift-the-world-cup-match-highlights-cwc23) | Metadatos | Resumen oficial de la final de la Copa Mundial de críquet de 2023, leído por el extractor genérico. |
| Bola | [Bola](https://www.bola.com/indonesia/read/8254977/usaha-keras-john-herdman-bisa-segera-lancar-berbahasa-indonesia-rutin-lontarkan-kosakata-baru-di-konferensi-pers) | Metadatos de Vidio | Reportaje deportivo de julio de 2026. El PC detectó tres calidades HLS y el teléfono reprodujo vídeo a 1280 × 720 con audio. La [muestra de 2016](https://www.bola.com/video/read/2679795/selebrasi-selebrasi-gol-ekspresif-timnas-indonesia-di-piala-aff-2016) dio HTTP 404 al obtener el medio. |
| MThai | [MThai](https://mthai.com/entertainment/282261.html) | Metadatos de YouTube | El artículo oficial presenta un avance cinematográfico en un reproductor insertado de YouTube. |
| Twitch | [`twitch.py`](https://www.twitch.tv/videos/6528877) | Metadatos | Vídeo público de Riot Games |
| Bandcamp | [`bandcamp.py`](https://benprunty.bandcamp.com/track/lanius-battle) | Metadatos | Pista de la banda sonora de Ben Prunty |
| Internet Archive | [`archiveorg.py`](https://archive.org/details/XD300-23_68HighlightsAResearchCntAugHumanIntellect) | Metadatos | Demostración informática de la conferencia FJCC de 1968 |
| TED | [`ted.py`](https://www.ted.com/talks/candace_parker_how_to_break_down_barriers_and_not_accept_limits) | Metadatos | Conferencia de Candace Parker |
| PeerTube | [`peertube.py`](https://framatube.org/videos/watch/9c9de5e8-0a1e-484a-b099-e80766180a6d) | Metadatos | Presentación de PeerTube por Framasoft |
| Mixcloud | [`mixcloud.py`](https://www.mixcloud.com/dholbach/cryptkeeper/) | Metadatos | Programa público de dholbach |

## Verificación reproducible

- `app/catalog/sites_catalog.json` conserva la relación completa de nombres y orígenes. Para recorridos automáticos se filtra `status == "direct"`. Las otras filas tienen `url` vacía. Las entradas se contrastan con `Sites.kt`. Hay 93 filas de inventario, con 42 accesos del directorio, 45 referencias, una herramienta local y cinco exclusiones.
- Las cinco pruebas de `SitesReferenceTest.kt` verifican los recuentos, los alias, los filtros de estado, las alternativas y la aceptación de enlaces públicos de otros dominios. La validación usa URLs de ejemplo y no solicita páginas.
- Los recorridos locales con Android simulado en español, inglés y portugués de Brasil comprobaron los filtros de categorías y alias, la ficha de Musical.ly, la alternativa de TikTok y la validación de formatos sin iniciar navegación. También se probaron el plegado del botón, el indicador de reproducción y la actualización manual de la lista con un título sin traducir. Estas comprobaciones se ejecutaron en una copia aislada de las vistas del navegador.
- Las cinco pruebas de `BrowserDiscoveryTest.kt` comprueban la prioridad del reproductor activo, duración, resolución, orígenes admitidos, deduplicación de fotos, rechazo de enlaces de sesión y límites del resultado.
- Las cinco pruebas JVM de `BrowserFormsTest.kt` cubren los tipos de archivo aceptados en formularios, la coherencia entre nombre y tipo, los enlaces de ventana nueva, la caducidad de una dirección directa y la selección de foto, vídeo, audio o documento. La ejecución QA69 pasó los cinco casos sin omisiones.
- El 18 de diciembre de 2026 **pasaron las 17 pruebas de `BrowserTest.kt` en el teléfono Android**. Comprueban el catálogo y sus iconos, alias, fichas manuales e históricas, URL rechazadas, privacidad del historial, marcadores, pestañas y el botón de descarga plegable. Dos pruebas de WebView usan documentos locales con las cargas de red desactivadas. La primera incluye audio, vídeo estructurado y portada. La segunda comprueba microdatos, un fondo CSS, un reproductor añadido tras la carga y la restricción de descarga del reproductor.
- Seis de esas 17 pruebas corresponden a la segunda revisión. Cubren la edición de accesos, los cambios en bloque, el aislamiento de las sugerencias, la búsqueda y cierre de pestañas, las proporciones del zoom y el guardado desde el visor. Se usan datos sintéticos y preferencias temporales. En el visor, la prueba genera un mapa de bits en memoria y sustituye la publicación por una función de prueba, sin crear archivos en el teléfono.
- Las seis pruebas compartidas de `BrowserWebTest.kt` usan un selector, metadatos y destinos sintéticos. Cubren el rechazo de carpetas y proveedores internos, las dos confirmaciones, el cambio de página, la cancelación, los lotes inválidos y los avisos de nueva pestaña y archivo. Pasaron en Robolectric y en la ronda 243 del 21121210G. Las pruebas no abren páginas de red, no adjuntan archivos personales y no entregan enlaces a otras aplicaciones.
- `PublicLinkDeviceTest` comprueba mediante el gestor de paquetes las asociaciones de Android con rutas de publicaciones y descarta las portadas y las secciones privadas de la muestra. En la ronda 243 pasaron los dos casos del manifiesto. Se comprobaron los enlaces de X y Twitter, Threads, Bluesky, Kwai, SnackVideo, Twitch, Reddit, Internet Archive, TED, ICC Cricket y Vidio. El usuario conserva la elección de la aplicación predeterminada.
- `BrowserDaysTest.kt` comprueba el calendario local, el cambio de hora, los encabezados y la selección por filtro. `BrowserLibraryHostTest.kt` recorre el historial, los marcadores, los accesos rápidos y las sugerencias con datos sintéticos. En la ejecución host13 pasaron los cuatro casos de calendario y los seis de interfaz. Después se añadieron dos casos para listas vacías en modo oscuro y en pantallas estrechas.
- En la carpeta de SnapSeal se pueden ejecutar las pruebas de lógica, las de interfaz local con Robolectric y las instrumentadas con el dispositivo de pruebas, en este orden.

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "org.snapseal.nativeapp.BrowserDiscoveryTest" --tests "org.snapseal.nativeapp.BrowserFormsTest" --tests "org.snapseal.nativeapp.BrowserDaysTest"
.\gradlew.bat -PhostTests=true :app:testDebugUnitTest --tests "org.snapseal.nativeapp.BrowserLibraryHostTest" --tests "org.snapseal.nativeapp.BrowserWebTest"
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=org.snapseal.nativeapp.BrowserTest,org.snapseal.nativeapp.BrowserWebTest"
```
