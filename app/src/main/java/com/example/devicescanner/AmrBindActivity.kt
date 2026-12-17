package com.example.devicescanner

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.CompositeBinding
import com.example.devicescanner.data.DeviceTypes
import com.example.devicescanner.data.SubDevice
import com.example.devicescanner.network.UsoConfigWriter

// Мастер привязки АМР-4.
// Занят = только слот с реальной привязкой УСО. Слоты, распределённые
// по группам, занятыми НЕ считаются и свободны для АМР.
// В FULL-режиме первой записью мастер пишет саму базу АМР.
class AmrBindActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BASE_HEX = "baseHex"
        const val EXTRA_OCCUPIED = "occupiedSlots"
        const val EXTRA_MAX_SLOT = "maxSlot"
        const val EXTRA_MODE = "mode"
        const val EXTRA_PRESET = "presetTitles"
        const val RESULT_RECORDS = "records"
        const val MODE_FULL = "FULL"
        const val MODE_AMEND = "AMEND"
        const val EXTRA_BASE_SN = "baseSn"
    }

    private lateinit var baseHex: String
    private val occupied = mutableSetOf<Int>()
    private var blockId = ""
    private var maxSlot = 64
    private var baseSn = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        baseHex = intent.getStringExtra(EXTRA_BASE_HEX) ?: run { finish(); return }
        baseSn = intent.getStringExtra(EXTRA_BASE_SN) ?: ""
        // Код блока: онлайн — базовый HEX, офлайн — уникальная метка,
// чтобы части одного блока можно было найти в таблице позже
blockId = if (baseHex.isBlank()) "OFF-" + System.currentTimeMillis()
          else baseHex.uppercase()
        occupied.addAll(intent.getIntArrayExtra(EXTRA_OCCUPIED)?.toList() ?: emptyList())
        maxSlot = intent.getIntExtra(EXTRA_MAX_SLOT, 64)
        showModeDialog()
    }

    // ===== Шаг 1: режим привязки =====
    private fun showModeDialog() {
        val amend = intent.getStringExtra(EXTRA_MODE) == MODE_AMEND

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 32, 64, 8)
        }

        val rg = RadioGroup(this)
        val rbConsecutive = RadioButton(this).apply { text = "Привязать подряд со слота:" }
        val rbManual = RadioButton(this).apply { text = "Раскидать вручную" }
        rbConsecutive.id = 1
        rbManual.id = 2
        rbConsecutive.isChecked = true
        rg.addView(rbConsecutive)
        rg.addView(rbManual)
        box.addView(rg)

        // Поле пустое — пользователь сам вводит номер слота
        // (объявляем ДО слушателей: они его используют)
        val slotInput = EditText(this).apply {
            setText("")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(slotInput)

        // Радиогруппа из кода не снимает выбор с соседа — снимаем сами,
        // чтобы режимы не могли быть выбраны одновременно
        rbConsecutive.setOnCheckedChangeListener { _, checked ->
            if (checked) rbManual.isChecked = false
            slotInput.isEnabled = checked
        }
        rbManual.setOnCheckedChangeListener { _, checked ->
            if (checked) rbConsecutive.isChecked = false
            slotInput.isEnabled = !checked
        }

        if (amend) {
            box.addView(TextView(this).apply {
                text = "Непривязанные части будут предложены на следующем шаге."
                setPadding(0, 16, 0, 0)
            })
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (amend) "Допривязка АМР-4" else "Привязка АМР-4")
            .setView(box)
            .setPositiveButton("Далее", null)   // обработчик назначим после show()
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setCancelable(false)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val text = slotInput.text.toString().trim()
            if (rbConsecutive.isChecked) {
                val n = text.toIntOrNull()
                if (n == null) {
                    Toast.makeText(this, "Введите стартовый слот", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (n !in 1..maxSlot) {
                    Toast.makeText(this, "Слот должен быть от 1 до $maxSlot", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }
            dialog.dismiss()
            showPartsDialog(rbConsecutive.isChecked, text.toIntOrNull() ?: 1, amend)
        }
    }

    // ===== Шаг 2: выбор частей =====
    private fun showPartsDialog(consecutive: Boolean, startSlot: Int, amend: Boolean) {
        val preset = intent.getStringArrayExtra(EXTRA_PRESET)?.toSet() ?: emptySet()

        val box = ScrollView(this).apply { setPadding(64, 32, 64, 8) }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            box.addView(this)
        }

        if (!amend) {
            inner.addView(CheckBox(this).apply {
                text = "АМР (обязательно)"
                isChecked = true
                isEnabled = false
            })
        }

        val parts = DeviceTypes.AMR4.subDevices.drop(1)
        val checks = parts.map { sub ->
            CheckBox(this).apply {
                text = sub.title
                isChecked = sub.title in preset
            } to sub
        }
        checks.forEach { (cb, _) -> inner.addView(cb) }

        AlertDialog.Builder(this)
            .setTitle("Что привязать?")
            .setView(box)
            .setPositiveButton("Далее") { _, _ ->
                val pickedParts = checks.filter { (cb, _) -> cb.isChecked }.map { (_, sub) -> sub }
                if (amend && pickedParts.isEmpty()) { finish(); return@setPositiveButton }

                // В FULL первой записью идёт сама база АМР — иначе блок терялся в таблице
                val baseSub: SubDevice? = if (amend) null else DeviceTypes.AMR4.subDevices.first()
                val picked = listOfNotNull(baseSub) + pickedParts

                val records = mutableListOf<CompositeBinding.SlotRecord>()
                if (consecutive) {
                    var currentSlot = startSlot
                    picked.forEach { sub ->
                        while (currentSlot <= maxSlot && isSlotReallyOccupied(currentSlot)) {
                            currentSlot++
                        }
                        if (currentSlot <= maxSlot) {
                            addRecord(sub, currentSlot, sub === baseSub, records)
                            currentSlot++
                        }
                    }
                    showSummary(records)
                } else {
                    manualAssign(picked, records, 0, baseSub)
                }
            }
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun addRecord(
        sub: SubDevice,
        slot: Int,
        isBase: Boolean,
        records: MutableList<CompositeBinding.SlotRecord>
    ) {
        // Офлайн: база неизвестна (пустая) — пишем пустой HEX,
        // он подтянется при обновлении ППК/КС после появления сети.
        // Раньше здесь часть молча выбрасывалась из записи.
        val hex = if (baseHex.isBlank()) ""
                  else if (isBase) baseHex
                  else DeviceTypes.partHex(baseHex, sub.offset) ?: return
        records.add(CompositeBinding.SlotRecord(
            slot = slot,
            hex = hex,
            title = sub.title,
            deviceType = DeviceTypes.AMR4.title,
            parentCode = blockId     // было: baseHex.uppercase()
        ))
    }

    // ===== Ручной выбор слота для каждой части =====
    private fun manualAssign(
        picked: List<SubDevice>,
        records: MutableList<CompositeBinding.SlotRecord>,
        index: Int,
        baseSub: SubDevice?
    ) {
        if (index == picked.size) { showSummary(records); return }
        val sub = picked[index]
        val isBase = (sub === baseSub)
        val title = if (isBase) "${sub.title} (база)" else sub.title

        val allSlots = (1..maxSlot).toList()
        AlertDialog.Builder(this)
            .setTitle("$title — выберите слот")
            .setItems(allSlots.map { s ->
                if (isSlotReallyOccupied(s) || records.any { it.slot == s }) "Слот $s — занят"
                else "Слот $s"
            }.toTypedArray()) { _, which ->
                val slot = allSlots[which]
                if (isSlotReallyOccupied(slot) || records.any { it.slot == slot }) {
                    Toast.makeText(this, "Слот $slot занят — выберите другой", Toast.LENGTH_SHORT).show()
                    manualAssign(picked, records, index, baseSub)   // переспрашиваем этот же пункт
                    return@setItems
                }
                addRecord(sub, slot, isBase, records)
                manualAssign(picked, records, index + 1, baseSub)
            }
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    /** Занят = только слот с реальной привязкой устройства. */
    private fun isSlotReallyOccupied(slot: Int): Boolean {
        return slot in occupied
    }

    // ===== Сводка =====
    private fun showSummary(records: List<CompositeBinding.SlotRecord>) {
        val text = records.joinToString("\n") { r ->
            val hx = if (r.hex.isBlank()) "— (позже)" else r.hex
            "Слот ${r.slot}: ${r.title} — HEX $hx"
        }
        AlertDialog.Builder(this)
            .setTitle("Сводка")
            .setMessage(text)
            .setPositiveButton("Привязать") { _, _ ->
                setResult(RESULT_OK, Intent().putExtra(
                    RESULT_RECORDS,
                    records.joinToString("\n") { r ->
    val extra = if (r.title == DeviceTypes.AMR4.subDevices.first().title) ";$baseSn" else ""
    "${r.slot};${r.hex};${r.title};${r.parentCode}$extra"
}
                ))
                finish()
            }
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }
}
