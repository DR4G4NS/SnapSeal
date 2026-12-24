# Idioma de la interfaz

En **Ajustes → Idioma → Idioma de la aplicación** puedes elegir español, inglés o portugués de Brasil. SnapSeal guarda la decisión en `preferences.uiLanguage`. Usa español si todavía no hay elección o si el idioma guardado es desconocido. Las preferencias de idioma de búsqueda, audio y subtítulos se guardan por separado. Sin preferencia de contenido, los temas de la portada siguen el idioma de la aplicación.

| Idioma | Preferencia | Recursos de Android |
| --- | --- | --- |
| Español | `es` | `res/values/*strings.xml` |
| English | `en` | `res/values-en/ui_language_strings.xml` |
| Português (Brasil) | `pt-BR` | `res/values-pt-rBR/ui_language_strings.xml` |

## Idioma del contenido

En la misma pantalla puedes buscar un idioma por su nombre, su denominación nativa o su etiqueta. La lista de pistas y subtítulos incluye 88 etiquetas. El buscador de vídeos usa las 83 que acepta el extractor de YouTube incluido. La aplicación conserva la distinción regional, por ejemplo entre español de Latinoamérica y de Estados Unidos. La selección automática compara primero la etiqueta completa y después el idioma, y prioriza subtítulos publicados sobre los automáticos.

Dentro de un vídeo, **Idioma del video** muestra exclusivamente las pistas de esa fuente. El interruptor controla los subtítulos. Las tarjetas de 128 × 162 dp permiten cambiar de pista y **Todos los idiomas** abre la lista completa si hay más de cinco opciones. Pulsa **Aplicar** para volver al reproductor o a la descarga. En un archivo que ya combina imagen y audio puede no ser posible sustituir la pista. Los códigos de idioma y la lista de pistas disponibles no equivalen a traducciones de la interfaz.

## Cobertura

El [catálogo de Kotlin](../app/src/main/kotlin/org/snapseal/nativeapp/UiLanguage.kt) contiene más de mil entradas propias para textos de pantalla, acciones, avisos, accesibilidad y plantillas con argumentos. Incluye inicio, búsqueda, colecciones, navegación, fotos, selector de formatos, cola de descargas, archivos, listas, bóveda, reproducción, herramientas y ajustes. Los 36 recursos de texto de Android también tienen equivalentes en ambos idiomas. El catálogo se consulta localmente y no requiere red.

El navegador conserva los títulos y URL de páginas, pestañas y marcadores. Las categorías se pueden buscar tanto en español como en el idioma elegido. Las fechas del historial se formatean según el idioma de la aplicación. Los sitios externos, los nombres de los servicios, el contenido multimedia y los diálogos de otras aplicaciones conservan el idioma que les corresponda. El catálogo local tampoco traduce los textos que escribe el usuario.

## Cómo añadir textos sin modificar datos del usuario

- Usa `uiLabel`, `uiText`, `heading` y `option` para etiquetas propias. Una clave desconocida se muestra tal como se recibió.
- Usa `label`, `dataHeading` y `dataOption` para títulos, enlaces, nombres propios y otros datos libres. Un marcador llamado «Descargar» debe conservar ese nombre.
- Para combinar ambos, usa una plantilla cerrada como `uiFormat("Opciones de {0}", titulo)`. Cada argumento se sustituye una vez. Sus llaves, barras y signos de dólar quedan intactos.
- Para cantidades, elige explícitamente el singular o el plural. Las etiquetas ya construidas con cifras, tamaños o nombres de sitios admitidos también se reconocen en `uiText`. No se intenta adivinar una frase que contiene texto libre.
- Cuando un nuevo texto se defina en XML, añade el mismo identificador en los dos directorios traducidos y conserva cada posición y tipo de argumento.

## Comprobación

[UiLanguageTest](../app/src/test/kotlin/org/snapseal/nativeapp/UiLanguageTest.kt) verifica el idioma predeterminado, la cobertura de las dos traducciones, las plantillas, los valores literales y la coincidencia de los identificadores y parámetros XML. Se ejecuta con `./gradlew :app:testDebugUnitTest --tests "*UiLanguageTest"`.

Estas pruebas verifican el catálogo. Para evaluar cada pantalla, abre la aplicación en los tres idiomas y comprueba la navegación, el filtro de sitios, los botones de descarga y los títulos de prueba. Mantén iguales los ajustes de contenido durante ese recorrido.
