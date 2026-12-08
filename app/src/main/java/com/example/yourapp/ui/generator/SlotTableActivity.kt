package com.example.yourapp.ui.generator

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R

class SlotTableActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_slot_table)

        val section = GeneratedSectionHolder.section
        val tvInfo = findViewById<TextView>(R.id.tvInfo)
        tvInfo.text = if (section != null) {
            "Сгенерировано слотов: ${section.slots.size}\nЗон: ${section.zones.size}\nППК: ${section.ppcs.size}"
        } else {
            "Данных нет — запустите мастер генерации заново"
        }
    }
}
