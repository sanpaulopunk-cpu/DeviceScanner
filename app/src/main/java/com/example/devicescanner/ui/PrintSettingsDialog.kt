package com.example.devicescanner.ui.printer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.example.devicescanner.data.printer.LabelBuffer
import com.example.devicescanner.data.printer.LabelPart
import com.example.devicescanner.data.printer.LabelRenderer
import com.example.devicescanner.data.printer.LabelSettings
import com.example.devicescanner.data.printer.LabelSize
import com.example.devicescanner.data.printer.NiimbotPrinter

object PrintSettingsDialog {

    fun show(ctx: Context) {
        val pad = (12 * ctx.resources.displayMetrics.density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun label(text: String) = TextView(ctx).apply {
            this.text = text
            setTextColor(0xB0B0B0.toInt())
            textSize = 13f
        }

        // ---------- Размер этикетки: 4 варианта ----------
        root.addView(label("Размер этикетки"))
        val sizeGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        val sizeOptions = LabelSize.values().map { it.shortName } + "40×70 буфер (10 шт 20×14)"
        sizeOptions.forEachIndexed { i, name ->
            sizeGroup.addView(RadioButton(ctx).apply {
                this.text = name
                id = i + 1
            })
        }
        val currentSize = if (LabelSettings.isBufferMode(ctx)) 3
        else LabelSize.values().indexOfFirst { it == LabelSettings.size(ctx) }.coerceAtLeast(0)
        sizeGroup.check(currentSize + 1)
        root.addView(sizeGroup)

        // ---------- Плотность печати 1..5 ----------
        root.addView(label("Плотность печати (1 — бледно, 5 — макс. износ головки)"))
        val densityGroup = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
        for (d in 1..5) {
            densityGroup.addView(RadioButton(ctx).apply {
                text = d.toString()
                id = d
            })
        }
        densityGroup.check(LabelSettings.density(ctx).coerceIn(1, 5))
        root.addView(densityGroup)

        // ---------- Строки 1–4: состав наклейки ----------
        root.addView(label("Состав наклейки (Строки 1–4)"))
        val partOptions = LabelPart.values().map { it.title } + "— пусто —"
        val spinners = mutableListOf<Spinner>()
        val savedParts = LabelSettings.parts(ctx)
        for (i in 0 until 4) {
            spinners.add(Spinner(ctx).apply {
                adapter = ArrayAdapter(
                    ctx, android.R.layout.simple_spinner_dropdown_item, partOptions
                )
                val p = savedParts.getOrNull(i)
                setSelection(
                    if (p == null) partOptions.size - 1
                    else LabelPart.values().indexOf(p)
                )
            })
            root.addView(spinners.last())
        }

        // ---------- Печать после привязки УСО ----------
        root.addView(label("Печать после привязки УСО"))
        val autoGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        val autoOptions = listOf("Всегда" to "always", "Спрашивать" to "ask", "Никогда" to "never")
        autoOptions.forEachIndexed { i, (title, code) ->
            autoGroup.addView(RadioButton(ctx).apply {
                text = title
                id = i + 1
                isChecked = LabelSettings.autoMode(ctx) == code
            })
        }
        root.addView(autoGroup)

        // ---------- Буфер 40×70: статус и ручная печать ----------
        root.addView(label("Буфер 40×70"))
        val bufLabel = TextView(ctx).apply {
            text = "Фрагментов: ${LabelBuffer.size} из ${LabelBuffer.CAPACITY}"
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        root.addView(bufLabel)

        fun refreshBufUi() {
            val n = LabelBuffer.size
            bufLabel.text = "Фрагментов: $n из ${LabelBuffer.CAPACITY}"
            printBufBtn.text = if (n > 0) "🖨 Печать сейчас ($n из ${LabelBuffer.CAPACITY})" else "🖨 Печать сейчас (буфер пуст)"
            printBufBtn.isEnabled = n > 0
            clearBufBtn.isEnabled = n > 0
        }

        val printBufBtn = Button(ctx).apply { isAllCaps = false; text = "" }
        printBufBtn.setOnClickListener {
            flushBufferNow(ctx)
            refreshBufUi()
        }
        root.addView(printBufBtn)

        val clearBufBtn = Button(ctx).apply {
            isAllCaps = false
            text = "🗑 Очистить буфер"
        }
        clearBufBtn.setOnClickListener {
            LabelBuffer.clear()
            Toast.makeText(ctx, "Буфер очищен", Toast.LENGTH_SHORT).show()
            refreshBufUi()
        }
        root.addView(clearBufBtn)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Настройки печати")
            .setView(root)
            .setCancelable(true)
            .create()

        fun save() {
            val sel = sizeGroup.checkedRadioButtonId - 1
            if (sel == sizeOptions.size - 1) LabelSettings.setBufferMode(ctx)
            else LabelSettings.setSize(ctx, LabelSize.values()[sel])

            LabelSettings.setDensity(ctx, densityGroup.checkedRadioButtonId.coerceIn(1, 5))

            val parts = spinners.map { sp ->
                val pos = sp.selectedItemPosition
                if (pos < 0 || pos >= LabelPart.values().size) null
                else LabelPart.values()[pos]
            }
            LabelSettings.setParts(ctx, parts)

            val autoIdx = autoGroup.checkedRadioButtonId
            if (autoIdx != View.NO_ID) LabelSettings.setAutoMode(ctx, autoOptions[autoIdx - 1].second)

            dialog.dismiss()
            Toast.makeText(ctx, "Настройки сохранены", Toast.LENGTH_SHORT).show()
        }

        dialog.setButton(AlertDialog.BUTTON_POSITIVE, "Сохранить") { _, _ -> save() }
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE, "Отмена") { _, _ -> dialog.dismiss() }
        dialog.show()
        refreshBufUi()
    }

    // Ручной выпуск буфера: печатает то, что накопилось, добивая лист пустыми ячейками
    private fun flushBufferNow(ctx: Context) {
        if (!NiimbotPrinter.get().connected) {
            Toast.makeText(ctx, "Принтер не подключён", Toast.LENGTH_LONG).show()
            return
        }
        val count = LabelBuffer.size
        val sheet = LabelBuffer.flush(padEmpty = true) { f ->
            LabelRenderer.renderFragment20x14(f.texts, f.qr)
        }
        if (sheet == null) {
            Toast.makeText(ctx, "Буфер пуст", Toast.LENGTH_SHORT).show()
            return
        }
        val main = Handler(Looper.getMainLooper())
        NiimbotPrinter.get().printBitmap(sheet, 1, LabelSettings.density(ctx)) { err ->
            main.post {
                Toast.makeText(
                    ctx,
                    if (err != null) "Печать: $err"
                    else "Буфер выпущен: $count фрагментов, резать 2×5",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
