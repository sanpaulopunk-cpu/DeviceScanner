package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.models.GenerationParams

object WizardState {
    var jkName: String = ""
    var params: GenerationParams? = null
    var ppcNames: List<String> = emptyList()
    var typicalNames: List<String> = emptyList()
    var typicalSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    var uniqueSuffix: String = "кв"
    var uniqueSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
}

class GenerationNamesActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_names)

        val etNames = findViewById<EditText>(R.id.etPPCNames)

        findViewById<Button>(R.id.btnNextNames).setOnClickListener {
            val names = etNames.text.toString()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (names.isEmpty()) {
                Toast.makeText(this, "Введите хотя бы одно название ППК/КС", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            WizardState.ppcNames = names
            startActivity(Intent(this, TypicalGroupsActivity::class.java))
        }
    }
}
