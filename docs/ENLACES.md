# Sitios que requieren pegar un enlace

En Android 17 se comprobó la búsqueda por nombre, el filtro y las dos acciones de las **45 fichas**. Para cada ficha se inyectó el mismo enlace de prueba a un MP4 de MDN. Se verificó que **Ver formatos** y **Abrir en el navegador** recibieran la dirección sin cambios, solo tras pulsar el botón correspondiente. El destinatario de cada acción era una función de prueba. Esta parte comprueba el formulario. La [cobertura de reproducción](COBERTURA.md) se mide por separado.

El 19 de diciembre de 2026 se consultaron desde el teléfono las cabeceras HTTPS de 24 portadas antiguas. Se usaron solicitudes HEAD sin seguir redirecciones. Seis devolvieron HTTP 200. Se leyeron desde el ordenador los primeros 64 KiB como máximo del HTML de esas seis portadas, sin ejecutar código. Un servidor que responde puede haber cambiado de propietario o de actividad.

Doce entradas manuales corresponden a servicios para adultos. Se validaron en [los lectores Kotlin](MOTOR_18.md) con documentos neutros. En el teléfono, las peticiones HEAD a las doce portadas recibieron diez respuestas 200 y dos 301. No se siguieron las redirecciones ni se probó contenido multimedia de estos servicios. La disponibilidad de la portada no demuestra que una publicación se pueda reproducir o guardar. Se omitieron los acortadores y los destinos históricos.

El 20 de diciembre se repitieron las solicitudes en el 21121210G. En los 24 dominios manuales hubo seis respuestas 200, seis redirecciones externas, ocho fallos de DNS, tres esperas agotadas y una petición no disponible. Los doce dominios de adultos volvieron a dar diez respuestas 200 y dos redirecciones. La tabla siguiente conserva la ronda del día 19.

| Ficha | Acceso | Cabecera en Android | Observación |
| --- | --- | --- | --- |
| Animalog | Por enlace | 302 | Redirección externa. No se siguió. |
| Anime FLV | Por enlace | Tiempo agotado | — |
| AnimeQ | Por enlace | 404 | — |
| AnimeYT | Por enlace | Sin resolución DNS | — |
| atozmp3 | Por enlace | Sin resolución DNS | — |
| Beeg | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| Cima4u | Por enlace | 302 | Redirección externa. No se siguió. |
| DailyTube | Por enlace | Tiempo agotado | — |
| Djpunjab | Por enlace | 200 | Nombre reconocible. No se confirmó una publicación. |
| Elanimeonline | Por enlace | Sin resolución DNS | — |
| EPorner | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| Erome | Por enlace | Sin petición | Sin coincidencia exacta de nombre en el paquete. |
| filmywap | Por enlace | Error TLS | — |
| Freshmaza | Por enlace | Sin resolución DNS | — |
| Fresh Videoz | Acortador | Sin petición | — |
| FunnyMP4 | Acortador | Sin petición | — |
| Hotsouth | Por enlace | Sin resolución DNS | — |
| IndianMoviePro | Por enlace | 302 | Redirección externa. No se siguió. |
| JKAnime | Por enlace | 200 | Se detectó un catálogo y código de redirección. No se ejecutó. |
| JoyMovies | Por enlace | 302 | Redirección externa. No se siguió. |
| LiveLeak | Histórico | Sin petición | — |
| Metacafe | Histórico | Sin petición | — |
| Mirchifun | Por enlace | 302 | Redirección externa. No se siguió. |
| Mp4Mania | Por enlace | 301 | Redirección externa. No se siguió. |
| Musical.ly | Histórico | Sin petición | — |
| Pagal Worlds | Acortador | Sin petición | — |
| Pornhub | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| Redtube | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| SAPO Vídeos | Histórico | Sin petición | — |
| SpankBang | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| Thumbzilla | Por enlace | Sin petición | Sin coincidencia exacta de nombre en el paquete. |
| Tube8 | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| tubetamil | Por enlace | Sin resolución DNS | — |
| videoming | Por enlace | 200 | La portada actual anuncia apuestas. |
| Vid.me | Histórico | Sin petición | — |
| Vine | Histórico | Sin petición | — |
| Vuclip | Por enlace | 200 | Portada genérica de una tienda de vídeo. |
| Wapking | Por enlace | Sin resolución DNS | — |
| XHamster | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| XNXX | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| XVideos | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| YeVideo | Por enlace | 200 | HTML sin título con redirección. |
| YouPorn | Por enlace | Sin petición | Módulo homónimo en el paquete. |
| YoVideo | Por enlace | Sin resolución DNS | — |
| Yum Video | Por enlace | 200 | HTML sin título con redirección. |

## Detección de artículos en WebView

En la ronda 290 se comprobó el recorrido del navegador con documentos locales para 25 dominios de 24 fichas. Anime FLV tiene dos dominios. En 21 documentos se presentó un reproductor de vídeo. En los otros cuatro se presentaron controles de MP3 con tasa de bits. La acción conservó la dirección del artículo y se retiró ante una condición de pago. Una vista previa aislada quedó fuera.

También se comprobó en un episodio de JKAnime simulado que el lector recibe la página que eligió el usuario aunque contenga un marco de YouTube. El análisis posterior corresponde al [lector de reproductores insertados](MOTOR_EMBEDS.md). Las [doce fichas de la categoría 18+](MOTOR_18.md#detección-dentro-del-navegador) se comprobaron aparte. La red de WebView estaba desactivada en todos estos casos. Estas pruebas no confirman actividad de los dominios ni disponibilidad de archivos.

## Cómo repetirlo

Con el APK de depuración y el de pruebas instalados, ejecuta el primer comando para probar los controles sin abrir esos sitios. El segundo es opcional y realiza las 24 solicitudes de red.

```powershell
adb -s $serial shell am instrument -w -e class 'org.snapseal.nativeapp.ReferenceCatalogTest#allTextEntriesResolveOnlyAnExplicitSubmission' org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell am instrument -w -e legacyHeaders true -e class 'org.snapseal.nativeapp.ReferenceCatalogTest#manualHttpsHeaders' org.snapseal.nativeapp.qa.test/androidx.test.runner.AndroidJUnitRunner
adb -s $serial shell run-as org.snapseal.nativeapp.qa cat cache/reference-head.tsv
```
