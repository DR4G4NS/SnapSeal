# Pausas de las descargas privadas

Al pausar una descarga privada, perder la red o salir del motor con un error controlado, SnapSeal espera a que el motor devuelva el control y cifra los archivos que permiten reanudarla. **El estado «En pausa» puede aparecer antes de que termine el cifrado.** Durante la descarga, la preparación de la copia y la reanudación hay archivos en claro dentro del espacio interno de la app.

El servicio puede continuar una transferencia pendiente con el dispositivo disponible y la Bóveda cerrada. Los archivos ya publicados conservan su formato y sus requisitos de acceso. Las descargas públicas siguen usando su ruta habitual.

## Qué hacer si aparece un aviso

| Aviso en la cola | Qué significa | Cómo continuar |
| --- | --- | --- |
| Pausa sin cifrar | La app no pudo confirmar que todos los fragmentos quedaran protegidos. Puede quedar contenido en claro dentro de la app. | Libera espacio y vuelve a abrir SnapSeal. Si la recuperación funciona, la fila pasa a «En pausa». También puedes reanudar o cancelar la tarea. |
| No se pudo restaurar la pausa | Falló la apertura de la tarea o de la copia. El motor queda detenido para evitar que sobrescriba el trabajo anterior. | Comprueba el espacio y vuelve a intentarlo. Si la clave del dispositivo se perdió o la copia está dañada, quizá tengas que cancelar y empezar de nuevo. |

Cancelar descarta el trabajo pendiente de esa transferencia. Los avisos usan textos fijos y omiten enlaces, nombres y mensajes del proveedor.

## Cómo se protege el progreso

1. [La cola](../app/src/main/kotlin/org/snapseal/nativeapp/Downloads.kt) coordina el cierre, la recuperación y la reanudación con un bloqueo por tarea. El trabajo de archivos ocurre fuera del hilo de interfaz. La carpeta es `noBackupFilesDir/transfers/<UUID>`.
2. [El almacenamiento](../app/src/main/kotlin/org/snapseal/nativeapp/VaultStorage.kt) genera una clave nueva por copia para [Streaming AEAD de Tink](https://developers.google.com/tink/streaming-aead). Protege esa clave con la clave existente de [Android Keystore](https://developer.android.com/privacy-and-security/keystore). La copia y su clave quedan vinculadas al identificador de la tarea con datos asociados distintos de los metadatos de la cola.
3. [La copia de pausa](../app/src/main/kotlin/org/snapseal/nativeapp/PrivateCheckpoint.kt) incluye los nombres, los fragmentos, las pistas a medio unir, los validadores HTTP y los registros de progreso del motor. Se escribe en `.snapseal-pause-v1.tmp`, se sincroniza y se vuelve a leer hasta el final autenticado. Solo tras comprobar cada archivo byte a byte se publica como `.snapseal-pause-v1` mediante un cambio de nombre atómico. Se sincroniza el directorio antes de retirar los originales.
4. Al reanudar, la app prepara los archivos que faltan en `.snapseal-pause-v1.open`. Comprueba el contenido completo antes de moverlos al directorio de trabajo. Un archivo anterior con el mismo nombre debe coincidir. La copia cifrada se conserva hasta sincronizar los archivos recuperados. El motor mantiene sus comprobaciones de origen y puede reiniciar la descarga si el servidor cambió el archivo o dejó de aceptar rangos.

## Límites y recuperación

- Si Android mata el proceso o se apaga el móvil, puede quedar trabajo en claro. Cuando se vuelve a cargar la cola, la app intenta proteger las tareas privadas que siguen registradas, incluidas las de versiones anteriores. Si encuentra una restauración a medias, solo descarta los fragmentos temporales cuyo contenido coincide con el inicio de los archivos de la copia. Ante un conflicto conserva ambos.
- Solo se limpia automáticamente una carpeta con identificador válido cuya tarea privada haya finalizado o se haya cancelado expresamente. La cola conserva los identificadores pendientes de limpieza para reintentarlo al cargar. Una carpeta sin fila ni marca de retirada queda intacta. El borrado de archivos no garantiza el borrado físico de la memoria.
- Pausar o reabrir puede requerir espacio para una segunda copia, además del formato cifrado. Se comprueba el espacio ya disponible para la app en esa carpeta con un margen de 4 MiB. La pausa no cuenta con posibles eliminaciones de caché ni pide a Android que libere datos de otras aplicaciones. En los archivos de rangos paralelos, los bloques vacíos de 128 KiB se representan sin copiar todos los ceros. El tiempo de pausa crece con los bytes que hay que leer, escribir y comprobar.
- Se admiten hasta 2 048 archivos ordinarios directamente dentro de la carpeta. Los enlaces simbólicos, carpetas ajenas, nombres incompatibles y archivos temporales que no se puedan identificar interrumpen el proceso. Si falta espacio o falla la verificación, se conserva el trabajo anterior y se muestra un aviso.
- Si un conversor crea otro archivo o cambia el tamaño o la fecha de modificación de un original durante la verificación, la app detiene la operación y avisa. Esta comprobación presupone que cada carpeta pertenece exclusivamente al motor de su tarea.
- El identificador de la tarea, el tamaño aproximado de la copia y los tiempos de modificación pueden seguir siendo visibles en el sistema de archivos. No hay recuperación remota. Borrar los datos de la aplicación o desinstalarla puede hacer irrecuperables los archivos.

## Pruebas aisladas

[PrivateCheckpointTest](../app/src/test/kotlin/org/snapseal/nativeapp/PrivateCheckpointTest.kt) usa archivos sintéticos y claves de prueba. Cubre archivos vacíos, registros de progreso, rangos dispersos, identificadores y claves distintos, corrupción, espacio insuficiente, cancelación e interrupciones durante ambas operaciones.

[PrivateCheckpointDeviceTest](../app/src/androidTest/kotlin/org/snapseal/nativeapp/PrivateCheckpointDeviceTest.kt) usa un MP4 de prueba, respuestas HTTPS simuladas, preferencias distintas, una carpeta temporal y un alias de Keystore desechable. Comprueba la posición de reanudación y el validador HTTP, la publicación en una Bóveda de prueba, el bloqueo tras detectar corrupción, la recuperación de la cola y el aislamiento de enlaces simbólicos.

[PrivateCheckpointHostTest](../app/src/hostTest/kotlin/org/snapseal/nativeapp/PrivateCheckpointHostTest.kt) comprueba que solo aparezcan los dos avisos locales de fallo y que una fila reutilizada oculte cualquier error del proveedor aunque empiece por el mismo texto.

En Android, QA363 completó las cuatro pruebas de `PrivateCheckpointDeviceTest` y las tres de [PrivateTransfersTest](../app/src/androidTest/kotlin/org/snapseal/nativeapp/PrivateTransfersTest.kt). En host, QA364 comprobó la fila de errores y QA369 completó los 17 casos de `PrivateCheckpointTest`, incluidas las dos verificaciones de cambios tardíos.

Las interrupciones simuladas no acreditan una recuperación completa ante un corte de corriente real. Queda pendiente medir el coste de pausar archivos grandes en distintos dispositivos.
