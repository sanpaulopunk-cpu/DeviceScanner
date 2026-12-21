package com.example.devicescanner.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SiteArchiveImportTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder("sites") }
    private val cache by lazy { temp.newFolder("cache") }
    private val csv = "#TABLE;Секция=1;Этаж=3\n#GROUPS\n1;Холл;Т\n2;кв 1;Д\n#DEVICES\n" +
        "№;Тип;Серийный;HEX;№группы;Блок\n1;ИПД;0000000000000001;0012ABCD;1;\n2;АМР;;;2;Тест"
    private fun importer(sites: Int = 10, tables: Int = 250) =
        SiteArchiveImport(root, cache, sites, tables, 250, setOf("export"))
    private fun table(name: String) = JSONObject().put("name", name).put("csv", csv)
    private fun record(site: String, name: String = "1.3", version: Int = 2): ByteArray =
        JSONObject().put("app", "DeviceScanner").put("version", version)
            .put("jk", site).put("table", table(name)).toString().toByteArray()
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
    private fun file(data: ByteArray, name: String = "Загрузки.zip") =
        SiteArchiveImport.Source(name) { data.inputStream() }

    @Test fun multipleSelectionsAndMultiSiteArchiveKeepTheOriginalCSV() {
        val a = file(zip("1.3.json" to record("Север"), "папка/1.3.JSON" to record("Юг")))
        val b = file(zip("2.7.json" to record("Север","2.7",1)), "Север (1).zip")
        val loader = importer()
        val plan = loader.prepare(listOf(a,b))
        assertTrue(root.listFiles()!!.isEmpty())
        assertTrue(cache.listFiles()!!.isEmpty())
        assertEquals(2,plan.addedSites.size)
        assertEquals(3,plan.tables.size)
        assertEquals(0,plan.errors)
        assertTrue(plan.summary().contains("Север"))
        val result = loader.save(plan)
        assertEquals(2,result.created)
        assertEquals(3,result.imported)
        for (f in listOf("Север/1.3.csv", "Север/2.7.csv", "Юг/1.3.csv"))
            assertArrayEquals(csv.toByteArray(), File(root,f).readBytes())
        val again = importer().prepare(listOf(a,b))
        assertEquals(3,again.duplicates)
        assertTrue(again.tables.isEmpty())
    }

    @Test fun appendWithoutOverwritingOrCollidingInsideSelection() {
        val dir = File(root, "Запад").apply { mkdir() }
        val original = File(dir, "1.3.csv").apply { writeText("личные изменения") }
        val loader = importer()
        val plan = loader.prepare(listOf(file(zip("a.json" to record("запад"),
            "b.json" to record("Запад","1.4"),"c.json" to record("Запад","1.4")))))
        assertEquals(2,plan.duplicates)
        assertEquals(1,plan.tables.size)
        assertEquals(0,plan.addedSites.size)
        assertEquals(1,loader.save(plan).imported)
        assertEquals("личные изменения",original.readText())
        assertEquals(csv,File(dir,"1.4.csv").readText())
    }

    @Test fun aFileCreatedAfterPreviewIsNeverOverwritten() {
        val loader = importer()
        val plan = loader.prepare(listOf(file(record("Дом"),"1.3.json")))
        File(root,"Дом").mkdir()
        val dest = File(root,"Дом/1.3.csv").apply { writeText("новый файл") }
        val done = loader.save(plan)
        assertEquals(1,done.skipped)
        assertEquals("новый файл",dest.readText())
    }

    @Test fun nestedZipFolderFallbackAndLegacyJson() {
        val old = JSONObject().put("tables",JSONArray().put(table("2.1")).put(table("2.2")))
        val rows = """{"version":1,"jk":"Сад","table":{"name":"Б","rows":[[1,"ИПД","0000ABCD"]]}}"""
        val loader = importer()
        val plan = loader.prepare(listOf(file(zip(
            "Набор/Парк.zip" to zip("a.json" to old.toString().toByteArray()),
            "Сквер/КС.csv" to csv.toByteArray(),
            "Б.json" to rows.toByteArray(),
            "__MACOSX/._Б.json" to byteArrayOf()
        ))))
        assertEquals(4,loader.save(plan).imported)
        assertEquals(csv,File(root,"Парк/2.1.csv").readText())
        assertEquals(csv,File(root,"Парк/2.2.csv").readText())
        assertEquals(csv,File(root,"Сквер/КС.csv").readText())
        assertEquals("1;ИПД;0000ABCD",File(root,"Сад/Б.csv").readText().trim())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun damagedFilesAndUnsafeNamesLeaveNoEmptyFolders() {
        val loader = importer()
        val plan = loader.prepare(listOf(file("PKbad".toByteArray()),file(zip(
            "../тест.json" to record("Не создавать"),"empty.json" to "{}".toByteArray(),
            "path.json" to record(".."),"out.json" to record("Новый","../выход"),
            "reserved.json" to record("export"),"huge.json" to ByteArray(1048577),
            "broken.csv" to "другой файл".toByteArray()
        ))))
        assertTrue(plan.errors >= 7)
        assertEquals(0,loader.save(plan).created)
        assertTrue(root.listFiles()!!.isEmpty())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun badEntryDoesNotHideValidTableOrCountAsImported() {
        val loader = importer()
        val plan = loader.prepare(listOf(file(zip("bad.json" to "{".toByteArray(),
            "ok.json" to record("Новый")))))
        assertEquals(1,plan.errors)
        assertEquals(1,loader.save(plan).imported)
        assertEquals(csv,File(root,"Новый/1.3.csv").readText())
    }

    @Test fun limitsIncludeExistingSitesAndExcludeServiceDirectory() {
        File(root,"export").mkdir()
        File(root,"ЖК").mkdir()
        val loader = importer(1,1)
        val plan = loader.prepare(listOf(file(record("ЖК")),file(record("ЖК","3.4")),file(record("Лишний"))))
        assertEquals(2,plan.limited)
        assertEquals(1,loader.save(plan).imported)
        assertFalse(File(root,"Лишний").exists())
    }
}
