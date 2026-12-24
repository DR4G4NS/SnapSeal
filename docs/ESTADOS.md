# Estados de WhatsApp y WhatsApp Business

## Uso

1. Abre **Estados de WhatsApp** y elige **WhatsApp** o **WhatsApp Business**. Cada edición conserva su propio permiso y su álbum.
2. Consulta el estado en la aplicación de origen. En SnapSeal toca **Seleccionar carpeta** y elige `Media` o `.Statuses` con el selector de Android. La guía de la barra superior ilustra los pasos. Si la cuenta es secundaria, elige su propia carpeta `Media`.
3. La lista muestra fotos y vídeos recientes. Puedes filtrar por tipo, ordenar, arrastrar para actualizar y abrir una ficha para deslizarte entre los elementos visibles. Las fotos permiten ampliar la imagen. El vídeo de la página activa tiene controles propios y se pausa al salir de la aplicación.
4. La flecha de una ficha guarda ese elemento. Para un lote, mantén pulsada una miniatura o toca el botón amarillo de descarga múltiple. Revisa la selección y toca **Guardar**. Al cancelar una selección no se copian archivos. Si una copia falla durante el lote, puedes reintentar las restantes.
5. En **Guardados** puedes ver tus copias de esa edición incluso después de desvincular el origen. El botón de verificación en la ficha reciente abre su copia. Los filtros y la posición de las dos listas se mantienen por separado durante la navegación. Atrás deshace la selección, vuelve del álbum a los recientes y finalmente cierra la pantalla.
6. **Compartir** y **Reenviar** necesitan una pulsación del usuario. Reenviar dirige la acción a la edición elegida. La aplicación receptora gestiona el destinatario y el envío.
7. En **Opciones de estados** puedes cambiar de carpeta o desvincularla. La confirmación de desvinculación conserva los archivos guardados. Para consultar otra cuenta de la misma edición elige su carpeta de nuevo.

## Alcance del acceso

- `StorageActions.kt` inicia el selector de árboles del sistema (SAF). Solo conserva lectura del origen elegido. `statusTreeMatches` descarta rutas reconocibles de la edición equivocada y URI ajenos al selector de árboles. Un proveedor puede devolver un identificador opaco, en cuyo caso la estructura del directorio y la elección del usuario determinan el origen.
- `StatusAccess.kt` separa los permisos y los índices de las dos aplicaciones. `statusItems` consulta los archivos inmediatamente dentro de `.Statuses`. Si se autoriza `Media` o su carpeta superior, se busca únicamente la subcarpeta esperada. No se recorren conversaciones, subcarpetas de estados, otras cuentas ni rutas de variantes de terceros. Android y el proveedor de documentos deciden qué carpetas pueden seleccionarse.
- La lectura se limita a la pantalla de estados. Se actualiza al volver al primer plano o al solicitar una actualización. La vista de guardados usa el índice local y puede abrirse sin el permiso de origen. No hay un observador global de archivos ni un servicio de descarga automática. Una revocación o un error de lectura muestra la opción de volver a elegir carpeta.
- Los marcadores de `StatusCopies` contienen únicamente una clave por edición con el identificador del original y el identificador de la copia. Se calcula el primero a partir del URI, la fecha de modificación y el tamaño disponibles. No se archivan nombres de remitentes. Las copias pedidas por el usuario sí conservan su nombre y destino en **Mis archivos**. Un cambio de URI, fecha o tamaño puede hacer que Android presente el mismo contenido como un elemento nuevo.
- `copySharedContent` publica una copia en el destino de descargas elegido mediante `publishCheckedMedia`. Se coteja el tamaño cuando está disponible y se vuelve a leer el destino para comprobar la integridad. `runBatch` conserva los elementos ya completados aunque se cancele el resto. Las operaciones de la galería no modifican ni eliminan originales.
- Se aceptan fotos JPG, JPEG, PNG, WebP, GIF, HEIC, HEIF y AVIF y vídeos MP4, 3GP, WebM, MKV, MOV y M4V. Se omiten nombres ocultos, archivos de tamaño cero conocido, carpetas y tipos declarados incompatibles. La reproducción efectiva depende de los códecs del teléfono. Solo aparecen los archivos que la aplicación de origen haya dejado en la carpeta accesible. No se recuperan estados caducados o eliminados sin copia previa.

## Correspondencia con la referencia local

Las clases se encuentran en `snaptube-analysis/jadx/sources/com/snaptube/premium/whatsapp/` y las vistas en `snaptube-apktool/res/layout/`. La implementación Kotlin, las ilustraciones de ayuda y las pruebas son propias.

| Referencia observada | Implementación en SnapSeal |
| --- | --- |
| `WhatsAppStatusActivity.java` (135, 160, 279), `activity_whatsapp_status.xml`, `fab_batch_download_layout.xml` | Pantalla de estados con acción flotante de lote que primero muestra la selección. |
| `WhatsAppStatusFragment.java` (164, 213–218, 252, 330, 380), `fragment_wa_mixed_list.xml` | Barra de 48 dp, ayuda, acceso a guardados, aviso temporal de nuevos estados, actualización manual y al volver a la aplicación. |
| `card_whatsapp_small_item.xml`, `wa_video_cover_layout.xml` | Dos columnas en teléfonos, más columnas en pantallas anchas, miniatura cuadrada, duración, marca de selección y acción de copia. El pie reserva al menos 44 dp para poder tocarlo. |
| `WhatsAppHowToUseFragment.java`, `fragment_whatsapp_status_how_to_use.xml` | Guía de tres pasos con dibujos locales de 120 dp en la versión ampliada. |
| `WhatsAppStatusHelper.java` (120, 181–186, 280–281, 330–336) | Rutas de las dos ediciones y elección explícita de la carpeta de la cuenta. Se mantiene una sola carpeta activa por edición. |
| `WhatsAppDownloadFragment.java` (83–97), `gallery/GalleryActivity.java` (120–125, 195–205, 248), `activity_gallery.xml` | Acceso a copias guardadas, indicador de copia disponible, cambio de página, guardado y reenvío manuales. |
| `gallery/ImageGalleryView.java`, `gallery/VideoGalleryView.java`, `view_whatsapp_gallery_image.xml`, `view_whatsapp_gallery_video.xml` | Visor local reutilizado en `LibraryGallery.kt`, con ampliación y reproducción de la página de vídeo activa. |

## Verificación reproducible

La ejecución QA54 pasó las cuatro pruebas instrumentadas en el teléfono conectado y las cinco pruebas de lógica en la JVM. El contenido de los estados y el destino de las copias fueron sintéticos.

- `StatusAlbumsTest` reúne cinco pruebas JVM para admisión de archivos, filtros independientes, orden y actualización de selecciones, reintento parcial y conteo de novedades visibles.
- `StatusGalleryTest` reúne cuatro pruebas instrumentadas. Incluyen árboles SAF sintéticos, la guía sin acceso, la separación de las ediciones, cancelación de selección, apertura de un PNG, cambio al vídeo, copia única y por lote, fallo parcial simulado, comprobación de los bytes y acceso al álbum después de desvincular.
- `StatusFixture` genera el PNG y un vídeo H.264 gris de dos segundos sin pista de audio. Usa un directorio privado aleatorio, `FileProvider`, un índice aislado y un destino de pruebas con verificación por lectura. Limpia sus propios archivos y preferencias al terminar. Las pruebas no necesitan WhatsApp, cuentas, contactos, permisos de almacenamiento compartido ni mensajes.
- `LibraryGalleryTest` complementa estas comprobaciones con fotos generadas localmente y nombres literales. Estas pruebas no validan el selector del proveedor real ni una entrega a aplicaciones externas.
