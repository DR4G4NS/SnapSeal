# SnapSeal · Guía para cambios en Android

## Separación de funciones

- Trabaja con JDK 21, SDK 37 y el wrapper del proyecto. Conserva los identificadores separados de QA y distribución. Para depurar usa QA y datos temporales.
- Localiza el recorrido afectado entre navegador, resolución de enlaces, selector, cola, procesamiento multimedia, publicación y biblioteca. Mantén cada cambio de un sitio en el lector correspondiente. Si modificas un parser común añade una muestra de otro sitio que ya funcione.
- Prueba enlace válido, redirección, respuesta incompleta y formato ausente. Una miniatura, un avance y un vídeo completo no son intercambiables. Limita la lectura de respuestas. No transfieras cookies del navegador al motor ni intentes eludir restricciones de acceso.
- Para lotes verifica orden, nombres repetidos, colisión de destino y fallo parcial. Para la bóveda verifica pérdida de red, cancelación, reanudación y archivos temporales tras cerrar el proceso. Evita que una tarea privada publique contenido en MediaStore o lo exponga en registros.
- Conserva la separación entre la edición Kotlin y la edición con compatibilidad. Para cambios multimedia revisa `docs/MULTIMEDIA.md`, los hashes, las licencias y la alineación de las bibliotecas ARM64. Nunca añadas APK de terceros ni árboles descompilados.

## Verificación

Ejecuta `./gradlew :app:testDebugUnitTest :app:assembleDebug`. Para cambios que dependan del entorno Android incluye `./gradlew :app:testDebugUnitTest -PhostTests=true` y la prueba instrumentada pertinente en un dispositivo de ensayo. Los casos externos de red requieren activación explícita.

Con las herramientas multimedia construidas, comprueba `./gradlew :app:assembleRelease -PmediaToolsDir=build/media/build -PnativeOnly=true` y repite sin `-PnativeOnly=true`. Copia el primer resultado antes de la segunda compilación. Verifica que ambas ediciones acepten la misma firma y que la edición Kotlin no incluya el adaptador opcional.

## Alcance de cada contribución

- Trabaja sobre el estado real del repositorio. Lee las instrucciones del módulo, revisa `git status --short` y conserva cualquier trabajo ajeno. Antes de editar, escribe qué cambia para la persona usuaria, qué debe seguir igual y cómo reproducir el problema.
- Limita cada PR a un comportamiento verificable y reversible. Como guía, si el cambio supera 300 líneas de lógica escritas a mano o cruza más de dos módulos, identifica cortes independientes. Si dividirlo rompe el contrato entre módulos, explica por qué deben viajar juntos. Cuenta pruebas, traducciones y código generado por separado.
- Separa las actualizaciones de dependencias, movimientos de archivos y reformateos generales. Prefiere ampliar un punto de extensión existente. Evita crear una capa de abstracción para un único caso o añadir otra responsabilidad a un archivo grande.
- Sigue la llamada desde la entrada hasta los datos y de vuelta a la interfaz. Anota consumidores, valores por defecto, permisos, persistencia y tareas concurrentes afectados. Revisa al menos un flujo vecino que comparte el mismo estado.
- Para corregir un fallo, reproduce el caso antes y añade una prueba que falle por la causa correcta. Verifica el camino esperado, una interrupción o error y la recuperación. No rebajes aserciones, ignores pruebas ni desactives controles para conseguir una ejecución verde.
- Si cambia un formato persistente, prueba la actualización desde datos de una versión anterior y conserva una salida segura para volver atrás. Distingue un cambio compatible de uno que exige migración.

## Antes de integrar

Revisa el diff completo y ejecuta `git diff --check`, también con `--cached` si hay cambios preparados. Mantén fuera claves de firma, datos de uso, credenciales, logs privados y salidas de compilación. Usa datos de prueba inventados y acotados. No registres tokens ni enlaces firmados.

En el PR deja una lista breve de los archivos o contratos afectados, la regresión que cubre cada prueba, los comandos y resultados reales, las plataformas pendientes de verificar y cómo deshacer el cambio. Si falla una comprobación requerida, documenta la causa y resuélvela antes de integrar. No publiques un binario desde una rama de contribución.
