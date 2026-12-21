package com.example.devicescanner.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipFile
import org.json.JSONObject

/** Read DeviceScanner exports locally and plan the changes before creating any project files. */
internal class SiteArchiveImport(
    private val root: File,
    private val cache: File,
    private val maxSites: Int,
    private val maxTables: Int,
    private val maxRows: Int,
    private val reserved: Set<String>
) {
    class Source(val name: String, val open: () -> InputStream)
    class Table(val site: String, val name: String, val csv: ByteArray)
    class Plan {
        val tables = mutableListOf<Table>()
        val addedSites = linkedSetOf<String>()
        var duplicates = 0
        var limited = 0
        var errors = 0
        val issues = mutableListOf<String>()

        fun issue(file: String, reason: String) {
            errors++
            if (issues.size < 4) issues.add(file.take(60) + " — " + reason.take(110))
        }

        fun summary(): String = buildString {
            if (tables.isEmpty()) append("Новых таблиц нет.")
            else {
                append("Новых ЖК: ${addedSites.size}   •   ППК/КС к добавлению: ${tables.size}\n")
                for ((site, group) in tables.groupBy { it.site }) {
                    val status = if (site in addedSites) "новый ЖК" else "добавить в ЖК"
                    append("\n$site — $status, таблиц: ${group.size}")
                }
            }
            if (duplicates > 0) append("\n\nСовпадений по имени: $duplicates. Существующие таблицы сохранятся.")
            if (limited > 0) append("\nПревышен лимит ЖК или ППК/КС. Пропущено: $limited.")
            if (errors > 0) append("\n\nОшибок: $errors\n" + issues.joinToString("\n"))
        }
    }

    private val mib = 1024 * 1024
    private var bytesLeft = 64L * mib
    private var entriesLeft = 6000
    private fun key(value: String) = value.lowercase(Locale.ROOT)
    private fun safe(value: String): String {
        val s = value.trim()
        require(s.isNotBlank() && s != "." && s != ".." && s.none { it.isISOControl() || it in "/\\:*?\"<>|" }
            && !s.endsWith('.') && s.toByteArray().size <= 244) { "Недопустимое имя ЖК или таблицы" }
        return s
    }

    private fun index(): MutableMap<String, File> =
        requireNotNull(root.listFiles()) { "Хранилище ЖК недоступно" }
            .filter { it.isDirectory && it.name !in reserved }.associateBy { key(it.name) }.toMutableMap()

    private fun names(dir: File): MutableSet<String> {
        if (!dir.exists()) return mutableSetOf()
        return requireNotNull(dir.listFiles()) { "Не удалось открыть папку ЖК" }
            .filter { it.name.endsWith(".csv", true) }
            .mapTo(mutableSetOf()) { key(it.nameWithoutExtension) }
    }

    private fun copy(input: InputStream, output: OutputStream, limit: Int, checksum: CRC32? = null): Int {
        val buffer = ByteArray(16384)
        var size = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return size
            size += n
            bytesLeft -= n
            require(size <= limit && bytesLeft >= 0) { "Слишком большой файл. Выберите меньше архивов." }
            checksum?.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
    }

    private fun document(input: InputStream, crc: Long? = null): String {
        val buf = ByteArrayOutputStream()
        val actual = CRC32()
        copy(input, buf, mib, actual)
        require(crc == null || actual.value == crc) { "Ошибка контрольной суммы" }
        return buf.toString("UTF-8").removePrefix("\uFEFF").also {
            require('\uFFFD' !in it && '\u0000' !in it) { "Нужен файл в кодировке UTF-8" }
        }
    }

    private fun archive(
        input: InputStream, fallback: String, plan: Plan, depth: Int, crc: Long? = null,
        accept: (String, String, String) -> Unit
    ) {
        // ZipFile checks the central directory. Never extract paths supplied by the archive.
        val temp = File.createTempFile("prime-site-", ".zip", cache)
        try {
            val actual = CRC32()
            temp.outputStream().use { copy(input, it, 24 * mib, actual) }
            require(crc == null || actual.value == crc) { "Повреждён вложенный ZIP" }
            ZipFile(temp).use { zip ->
                require(zip.size() <= entriesLeft) { "Слишком много файлов в ZIP" }
                entriesLeft -= zip.size()
                val files = zip.entries()
                var matched = false
                while (files.hasMoreElements()) {
                    val entry = files.nextElement()
                    val parts = entry.name.replace('\\', '/').split('/')
                    val file = parts.last()
                    if (entry.isDirectory || "__MACOSX" in parts || file.startsWith("._")) continue
                    val ext = key(file.substringAfterLast('.', ""))
                    if (ext !in listOf("json", "csv", "zip")) continue
                    matched = true
                    val label = "$fallback / $file"
                    try {
                        require(parts.none { it.isBlank() || it == "." || it == ".." }) { "Некорректный путь в ZIP" }
                        val parent = parts.dropLast(1).lastOrNull() ?: fallback
                        zip.getInputStream(entry).use { stream ->
                            when (ext) {
                                "zip" -> {
                                    require(depth == 0) { "Выберите вложенный ZIP отдельно" }
                                    archive(stream, file.substringBeforeLast('.'), plan, depth + 1, entry.crc, accept)
                                }
                                "json" -> readJson(document(stream, entry.crc), parent, plan, label, accept)
                                "csv" -> accept(parent, file.substringBeforeLast('.'), document(stream, entry.crc))
                            }
                        }
                    } catch (e: Exception) {
                        plan.issue(label, explanation(e))
                    }
                    if (bytesLeft < 0) break
                }
                require(matched) { "В архиве нет таблиц JSON или CSV" }
            }
        } finally {
            temp.delete()
        }
    }

    private fun explanation(e: Exception) = when (e) {
        is IllegalArgumentException -> e.message ?: "Проверьте формат таблицы"
        is java.util.zip.ZipException -> "ZIP повреждён или защищён паролем"
        is org.json.JSONException -> "Некорректный JSON"
        else -> "Не удалось прочитать файл"
    }

    private fun readJson(raw: String, fallback: String, plan: Plan, label: String,
                         accept: (String, String, String) -> Unit) {
        val root = JSONObject(raw)
        require(!root.has("app") || root.optString("app") == "DeviceScanner") { "Файл другого приложения" }
        val single = root.optJSONObject("table")
        val many = root.optJSONArray("tables")
        val count = if (single != null) 1 else many?.length() ?: 0
        require(count in 1..2500) { "Не найдены таблицы ППК/КС" }
        val jk = (root.opt("jk") as? String)?.trim().orEmpty().ifBlank { fallback }
        for (i in 0 until count) {
            try {
                val t = single ?: requireNotNull(many).getJSONObject(i)
                val site = (t.opt("jk") as? String)?.trim().orEmpty().ifBlank { jk }
                val name = (t.opt("name") as? String).orEmpty()
                val csv = (t.opt("csv") as? String)?.takeIf { it.isNotBlank() } ?: legacy(t)
                accept(site, name, csv)
            } catch (e: Exception) {
                plan.issue(if (count == 1) label else "$label №${i + 1}", explanation(e))
            }
        }
    }

    private fun legacy(t: JSONObject): String = buildString {
        val rows = requireNotNull(t.optJSONArray("rows")) { "Нет данных таблицы" }
        require(rows.length() in 1..maxRows) { "Нет строк или превышен лимит слотов" }
        fun field(s: String) = s.also { require(it.none { c -> c == ';' || c == '\n' || c == '\r' }) { "Некорректное поле" } }
        val section = field(t.optString("section", ""))
        val floor = field(t.optString("floor", ""))
        if (section.isNotEmpty() || floor.isNotEmpty()) appendLine("#TABLE;Секция=$section;Этаж=$floor")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONArray(i)
            require(row.length() in 3..8) { "Неподдерживаемая строка" }
            appendLine((0 until row.length()).joinToString(";") { j -> field(row.optString(j, "")) })
        }
    }

    private fun validated(csv: String): ByteArray {
        val value = csv.removePrefix("\uFEFF")
        val numbers = mutableSetOf<Int>()
        var groups = false
        var header = false
        for (line in value.lineSequence().map { it.trim() }) {
            when {
                line.isEmpty() || line.startsWith("#TABLE;") -> continue
                line == "#GROUPS" -> { groups = true; continue }
                line == "#DEVICES" -> { groups = false; continue }
                groups -> {
                    require(line.substringBefore(';').toIntOrNull() != null && ';' in line) { "Проверьте группы" }
                    continue
                }
                line.startsWith("№;") -> { header = true; continue }
            }
            val n = line.substringBefore(';').trim().toIntOrNull()
            require(n != null && n in 1..maxRows && numbers.add(n) && line.count { it == ';' } >= 2) {
                "Проверьте формат и номера слотов"
            }
        }
        require(header || numbers.isNotEmpty()) { "Нет таблицы устройств" }
        return value.toByteArray(Charsets.UTF_8)
    }

    fun prepare(sources: List<Source>): Plan {
        val sites = index()
        val existing = mutableMapOf<String, MutableSet<String>>()
        val plan = Plan()
        val accept: (String, String, String) -> Unit = add@{ siteName, tableName, content ->
            val site = safe(siteName)
            val name = safe(tableName)
            val id = key(site)
            require(reserved.none { key(it) == id }) { "Зарезервированная папка" }
            val folder = sites[id] ?: File(root, site)
            require(folder.canonicalFile == File(root.canonicalFile, folder.name) && (!folder.exists() || folder.isDirectory)) {
                "Папка ЖК недоступна"
            }
            val csv = validated(content)
            val used = existing.getOrPut(id) { names(folder) }
            if (key(name) in used) { plan.duplicates++; return@add }
            if ((id !in sites && sites.size >= maxSites) || used.size >= maxTables) {
                plan.limited++
                return@add
            }
            if (id !in sites) {
                sites[id] = folder
                plan.addedSites.add(folder.name)
            }
            used.add(key(name))
            plan.tables.add(Table(folder.name, name, csv))
        }
        for (source in sources) {
            try {
                require(bytesLeft >= 0) { "Объём превышен. Выберите меньше файлов." }
                source.open().buffered().use { input ->
                    input.mark(4)
                    val zip = input.read() == 80 && input.read() == 75
                    input.reset()
                    val fallback = source.name.substringBeforeLast('.')
                    if (zip) archive(input, fallback, plan, 0, accept = accept)
                    else readJson(document(input), fallback, plan, source.name, accept)
                }
            } catch (e: Exception) {
                plan.issue(source.name, explanation(e))
            }
        }
        return plan
    }

    class Result(val created: Int, val imported: Int, val skipped: Int, val failed: Int)

    fun save(plan: Plan): Result = synchronized(lock) {
        val sites = index()
        var imported = 0
        var skipped = 0
        var failed = 0
        var created = 0
        for ((site, group) in plan.tables.groupBy { it.site }) {
            val id = key(safe(site))
            val folder = sites[id] ?: File(root, site)
            if (id !in sites && sites.size >= maxSites) { skipped += group.size; continue }
            val new = !folder.exists()
            if (folder.canonicalFile != File(root.canonicalFile, site) ||
                reserved.any { key(it) == id } || (new && !folder.mkdir()) || !folder.isDirectory) {
                failed += group.size
                continue
            }
            val used = try { names(folder) } catch (_: Exception) {
                if (new) folder.delete()
                failed += group.size
                continue
            }
            for (table in group) {
                val name = key(table.name)
                if (name in used || used.size >= maxTables) { skipped++; continue }
                try {
                    val destination = File(folder, safe(table.name) + ".csv")
                    val temp = File.createTempFile("prime-", ".tmp", folder)
                    try {
                        temp.writeBytes(table.csv)
                        if (!destination.createNewFile()) { skipped++; continue }
                        // Reserve the name exclusively, then atomically replace only our empty file.
                        if (!temp.renameTo(destination)) {
                            destination.delete()
                            throw java.io.IOException()
                        }
                        used.add(name)
                        imported++
                    } finally {
                        temp.delete()
                    }
                } catch (_: Exception) { failed++ }
            }
            if (new) {
                if (used.isEmpty()) folder.delete()
                else { sites[id] = folder; created++ }
            }
        }
        Result(created, imported, skipped, failed)
    }

    companion object { private val lock = Any() }
}
