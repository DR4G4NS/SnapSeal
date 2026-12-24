# Selección de vídeos por lotes

## Uso

Mantén pulsado un vídeo de los resultados de búsqueda o una tarjeta grande de la portada. SnapSeal abre los vídeos de las páginas ya cargadas en su orden original y marca solo el que pulsaste. Para los cinco primeros empieza arriba. A partir del sexto deja dos vídeos anteriores como contexto. Si la pantalla es baja o la letra ocupa más espacio, recoloca la fila para mantenerla visible.

El menú de tres puntos conserva **Seleccionar varios** y las acciones del vídeo. La pulsación breve abre el vídeo y el icono de descarga abre su selector individual. **Seleccionar varios**, el botón de selección general y los enlaces compartidos conservan la selección inicial completa. Un canal, una lista, un directo o un resultado que desapareció de la página durante la interacción conservan el menú de opciones.

En el lote, toca una fila para cambiar su marca. El indicador de la cabecera distingue las selecciones vacía, parcial y completa. **Volver al principio** aparece al desplazarse y conserva las marcas. Está en la cabecera para mantener libre el acceso a **Cambiar nombre** en cada fila. Sin elementos seleccionados, las acciones de descargar, escuchar y añadir a la cola quedan deshabilitadas. **Descargar** abre primero la revisión de calidad y privacidad.

## Referencia funcional

Las rutas Java parten de `snaptube-analysis/jadx/sources/` y los diseños de `snaptube-apktool/res/layout/`. La implementación Kotlin se escribió para los datos y controles propios de SnapSeal.

| Referencia local | Comportamiento observado |
| --- | --- |
| `p396o/ny9.java`, líneas 86–107 y 157–165 | Reúne los vídeos aptos entre tarjetas mixtas y subtarjetas. La pulsación larga aporta una selección inicial de una tarjeta. |
| `com/snaptube/multiselect/MultiSelectDownloadFragment.java`, líneas 181–204, 264–282 y 322–330 | Entrega al adaptador la lista y la selección por separado. La posición inicial es cero para índices hasta cuatro y el índice menos dos para los siguientes. |
| `p396o/oa7.java`, `p396o/ey0.java` y las clases `SearchVideoSelectViewHolder.java` y `SelectAllViewHolder.java` de `com/snaptube/multiselect/viewholder/` | Las filas alternan su marca. El indicador general distingue la selección parcial de las dos extremas. |
| `card_search_video_select.xml`, `fragment_multi_select_download.xml` | Marca de 20 dp, portada de 120 × 72 dp con 8 dp de margen vertical, título de dos líneas, contador, descarga y regreso arriba. SnapSeal reduce la portada en ventanas estrechas y conserva el renombrado, la escucha y la cola. |

## Implementación y límites

- `batchFromVideo(clip, batch, fallback)` consulta una sola vez las filas actuales al recibir el gesto. La entrada se identifica por la URL y el índice de publicación. El título o la miniatura pueden cambiar sin perder la selección. Los resultados de las páginas ya están aplanados cuando llegan a la tarjeta.
- `BatchSelection.kt` elimina duplicados y omite directos, índices inválidos y enlaces que no superen la validación HTTPS. La entrada por pulsación larga excluye también canales y listas. El desplazamiento se calcula después de filtrar. La copia local permite cambiar nombres sin modificar la búsqueda.
- `batchLinks(links, privateSession)` conserva la ruta del botón general, la revisión de enlaces y el contexto de reproducción privada del navegador. El gesto nuevo se usa en tarjetas públicas de vídeo. No solicita páginas adicionales ni intenta descargar emisiones en curso.
- Las acciones se aplican en el orden de la lista. Cerrar el lote descarta las marcas. La revisión de calidad requiere una confirmación independiente para iniciar las transferencias.

## Pruebas

| Clase | Verificación |
| --- | --- |
| `BatchSelectionTest` | Cinco pruebas JVM de posición inicial, listas mixtas, duplicados y partes distintas de un mismo enlace, resultados ausentes, edición de títulos, cambio de página y selección general. |
| `BatchGestureTest` | En Android se ejercitan la pulsación larga en resultados y portada, el menú de tres puntos, la descarga individual disponible, la fila visible, el contador, el regreso al inicio y la revisión de un único elemento. Las pruebas usan títulos sintéticos y no confirman transferencias. |
| `ShareTest#shareTextListAndClipDataInOneSelection` | Comprueba que al compartir varios enlaces válidos sigan marcados inicialmente todos ellos. |

Las cinco pruebas JVM pasaron en la compilación QA135 y en el entorno Kotlin aislado. En el teléfono Android se verificó el caso de enlaces compartidos en QA135. Los tres casos de `BatchGestureTest` pasaron en QA137, incluido el regreso al inicio antes de revisar la calidad del único vídeo seleccionado.
