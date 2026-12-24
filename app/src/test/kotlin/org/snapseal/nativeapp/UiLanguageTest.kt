package org.snapseal.nativeapp

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class UiLanguageTest {
    @Test fun spanishIsDefaultAndLanguageSettingsStayIndependent() {
        assertEquals(listOf("es", "en", "pt-BR"), uiLanguages.keys.toList())
        assertEquals("es", uiLanguageCode(null))
        assertEquals("es", uiLanguageCode("fr"))
        assertEquals("es", uiLanguageCode("pt"))
        assertEquals("pt-BR", uiLanguageCode("pt-BR"))
        assertEquals("Descargar", translateUi("Descargar", "fr"))
        assertEquals("Descargar", translateUi("Descargar", "es"))
        assertEquals("Download", translateUi("Descargar", "en"))
        assertEquals("Baixar", translateUi("Descargar", "pt-BR"))
    }

    @Test fun labelsAcrossTheAppHaveBothTranslations() {
        val examples = listOf(
            Triple("Buscar", "Search", "Pesquisar"),
            Triple("Mis archivos", "My files", "Meus arquivos"),
            Triple("Bóveda", "Vault", "Cofre"),
            Triple("Reproducción automática", "Autoplay", "Reprodução automática"),
            Triple("Ajustes", "Settings", "Configurações"),
            Triple("Idioma de la aplicación", "App language", "Idioma do app"),
            Triple("Volver al principio", "Back to top", "Voltar ao início"),
            Triple("Herramientas", "Tools", "Ferramentas")
        )
        for ((es, en, pt) in examples) {
            assertEquals(es, translateUi(es, "es"))
            assertEquals(en, translateUi(es, "en"))
            assertEquals(pt, translateUi(es, "pt-BR"))
        }
    }

    @Test fun allSlotsArePresentAndNoCatalogEntryIsEmpty() {
        val slot = Regex("""\{(\d+)\}""")
        fun indices(template: String) = slot.findAll(template).map { it.groupValues[1] }.sorted().toList()
        assertTrue(uiCatalog.size >= 900)
        for ((source, words) in uiCatalog) {
            assertTrue(source.isNotBlank())
            assertTrue(source, words.en.isNotBlank() && words.pt.isNotBlank())
            val original = indices(source)
            assertEquals(source, original, indices(words.en))
            assertEquals(source, original, indices(words.pt))
            assertEquals(source, original.indices.map { it.toString() }, original)
            assertEquals(source, translateUi(source, "es"))
            assertEquals(source, words.en, translateUi(source, "en"))
            assertEquals(source, words.pt, translateUi(source, "pt-BR"))
        }
    }

    @Test fun numericLabelsWorkWithMultipleSlotsSizesAndFileCounts() {
        assertEquals("Download (12)", translateUi("Descargar (12)", "en"))
        assertEquals("Salvar (5)", translateUi("Guardar (5)", "pt-BR"))
        assertEquals("3 of 6 digits", translateUi("3 de 6 dígitos", "en"))
        assertEquals("Download  ·  10,5 MB", translateUi("Descargar  ·  10,5 MB", "en"))
        assertEquals("Restore 1 file?", translateUi("¿Restaurar 1 archivo?", "en"))
        assertEquals("Desbloquear 3 arquivos?", translateUi("¿Desbloquear 3 archivos?", "pt-BR"))
        assertEquals("1 view", translateUi("1 vista", "en"))
        assertEquals("1.234 visualizações", translateUi("1.234 vistas", "pt-BR"))
        assertEquals("2.1 M views", formatUi("{0} vistas", "en", "2.1 M"))
        assertEquals("0.2.0 · Open source", translateUi("0.2.0 · Código abierto", "en"))
    }

    @Test fun siteControlsAcceptOnlyTheKnownServices() {
        assertEquals("Instagram link", translateUi("Enlace de Instagram", "en"))
        assertEquals("Link do Instagram", translateUi("Enlace de Instagram", "pt-BR"))
        assertEquals("Paste a YouTube link", translateUi("Pega el enlace de YouTube", "en"))
        assertEquals("O WhatsApp Business não está instalado.",
            translateUi("WhatsApp Business no está instalado.", "pt-BR"))
        assertEquals("Enlace de otra persona", translateUi("Enlace de otra persona", "en"))
        assertEquals("Enlace de 123", translateUi("Enlace de 123", "en"))
        for (site in sites) {
            assertEquals("${site.name} link", translateUi("Enlace de ${site.name}", "en"))
            assertEquals("Link do ${site.name}", translateUi("Enlace de ${site.name}", "pt-BR"))
        }
    }

    @Test fun browserLabelsAndSingularCountsStayLocalized() {
        assertEquals("1 tab", translateUi("1 pestaña", "en"))
        assertEquals("2 guias", translateUi("2 pestañas", "pt-BR"))
        assertEquals("1 imagem", translateUi("1 imagen", "pt-BR"))
        assertEquals("1 item", translateUi("1 elemento", "en"))
        assertEquals("1 link", translateUi("1 enlace", "pt-BR"))
        assertEquals("1 reply", translateUi("1 respuesta", "en"))
        assertEquals("Websites", translateUi("Sitios web", "en"))
        assertEquals("Histórico", translateUi("Historial", "pt-BR"))
        assertEquals("More options for History",
            formatUi("Más opciones de {0}", "en", translateUi("Historial", "en")))
        assertEquals("Fechar guia · Descargar", formatUi("Cerrar pestaña · {0}", "pt-BR", "Descargar"))
    }

    @Test fun dynamicValuesAreNeverTreatedAsTemplatesOrTranslatedLabels() {
        val name = "Descargar {0} \$1 \\ Ruta 🎵"
        assertEquals("Delete “$name”?", formatUi("¿Eliminar «{0}»?", "en", name))
        assertEquals("¿Eliminar «$name»?", formatUi("¿Eliminar «{0}»?", "es", name))
        assertEquals("Mais opções de $name", formatUi("Más opciones de {0}", "pt-BR", name))
        assertEquals("More options for Ajustes", formatUi("Más opciones de {0}", "en", "Ajustes"))
        assertEquals("Photo 2 · $name", formatUi("Foto {0} · {1}", "en", "2", name))
        val freeText = listOf("", "  ", "Perfil de Sofía", "Descargar el verano",
            "https://example.org/Mis%20archivos", "Cerrar pestaña · Mi vídeo", name)
        for (text in freeText) assertEquals(text, translateUi(text, "pt-BR"))
    }

    @Test fun localizedAndroidResourcesHaveMatchingFormatSpecifiers() {
        val res = listOf(File("src/main/res"), File("app/src/main/res"))
            .first { File(it, "values/site_strings.xml").isFile }
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val placeholder = Regex("""%[0-9]+[$][ds]""")
        fun strings(dir: String): Map<String, List<String>> = buildMap {
            for (file in File(res, dir).listFiles().orEmpty().filter { it.name.endsWith("strings.xml") }) {
                val entries = parser.parse(file).getElementsByTagName("string")
                for (i in 0 until entries.length) {
                    val entry = entries.item(i) as Element
                    if (entry.getAttribute("translatable") == "false") continue
                    val key = entry.getAttribute("name")
                    assertTrue(key, key !in this && entry.textContent.isNotBlank())
                    put(key, placeholder.findAll(entry.textContent).map { it.value }.sorted().toList())
                }
            }
        }
        val spanish = strings("values")
        assertTrue(spanish.isNotEmpty())
        assertEquals(spanish, strings("values-en"))
        assertEquals(spanish, strings("values-pt-rBR"))
    }
}
