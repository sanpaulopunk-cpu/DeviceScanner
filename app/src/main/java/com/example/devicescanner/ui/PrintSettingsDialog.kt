package com.example.devicescanner.ui.printer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import com.example.devicescanner.data.printer.LabelPart
import com.example.devicescanner.data.printer.LabelSettings
import com.example.devicescanner.data.printer.LabelSize

// Диалог настроек печати (замена старого).
// Все группы — RadioGroup: только один выбор, снять отмеченное нельзя.
// Вариант «40x70 буфер» хранится отдельным значением (BUFFER_SIZE_NAME).
object PrintSettingsDialog {

    fun show(ctx: Context) {
        val pad = (12 * ctx.resources.displayMetrics.density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun label(text: String) = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.GRAY)
            textSize = 13f
        }

        // ---------- Размер этикетки: 4 варианта ----------
        root.addView(label("Размер этикетки"))
        val sizeGroup = RadioGroup(ctx).apply { orientation = RadioGroup.VERTICAL }
        val sizeOptions = LabelSize.values().map { it.shortName } + "40×70 буфер (10 шт 20×14)"
        sizeOptions.forEachIndexed { i, name ->
            sizeGroup.addView(RadioButton(ctx).apply {
                this.text = name
                id = i + 1 // стабильные id: 1..4
            })
        }
        // Начальная отметка: ровно одна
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
    }
}
