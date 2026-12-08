package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.generators.SectionGenerator
import com.example.yourapp.data.models.GenerationParams
import com.example.yourapp.data.models.Section

object GeneratedSectionHolder {
    var section: Section? = null
}

class GenerationNamesActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_names)

        val etZoneTemplate = findViewById<EditText>(R.id.etZoneTemplate)
        val etPPCNames = findViewById<EditText>(R.id.etPPCNames)

        val params = intent.getSerializableExtra("GENERATION_PARAMS") as? GenerationParams

        findViewById<Button>(R.id.btnGenerate).setOnClickListener {
            if (params == null) {
                Toast.makeText(this, "Параметры не переданы", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val zoneTemplate = etZoneTemplate.text.toString().ifBlank { "{N}кв" }
            val ppcNames = etPPCNames.text.toString()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val section = SectionGenerator.generate(params, zoneTemplate, ppcNames)
            GeneratedSectionHolder.section = section
            startActivity(Intent(this, SlotTableActivity::class.java))
        }
    }
}
