package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.generators.SectionGenerator

object WizardState {
    var jkName: String = ""
    var params: com.example.yourapp.data.models.GenerationParams? = null
    var ppcNames: List<String> = emptyList()
    var typicalNames: List<String> = emptyList()
    var typicalSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    var uniqueSuffix: String = "кв"
    var uniqueSlots: MutableMap<Int, Set<Int>> = mutableMapOf()
    // Квартиры на этажах-исключениях: ключ = этаж, значение = количество квартир
    var exceptionFlats: MutableMap<Int, Int> = mutableMapOf()
        // Номера этажей-исключений, добавленные на первом экране исключений
    var exceptionFloorList: MutableList<Int> = mutableListOf()

}

class GenerationNamesActivity : AppCompatActivity() {

    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_names)

        val params = WizardState.params
        if (params == null) {
            Toast.makeText(this, "Параметры не заданы — начните заново", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        container = findViewById(R.id.ppcNamesContainer)
        val (startFloor, endFloor) = SectionGenerator.parseFloorsRange(params.floors)
        val excluded = SectionGenerator.parseExclusions(params.exclusions)

        // Одно поле на каждый не-исключённый этаж
        for (floor in startFloor..endFloor) {
            if (floor in excluded) continue
            val et = EditText(this).apply {
                hint = "Этаж $floor — название ППК/КС"
                isSingleLine = true
            }
            container.addView(et)
        }

        findViewById<Button>(R.id.btnNextNames).setOnClickListener {
            val names = mutableListOf<String>()
            for (i in 0 until container.childCount) {
                val et = container.getChildAt(i) as EditText
                val text = et.text.toString().trim()
                names.add(if (text.isEmpty()) "Этаж ${i + startFloor}" else text)
            }
            if (names.distinct().size != names.size) {
                Toast.makeText(this, "Названия ППК/КС должны быть разными", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            WizardState.ppcNames = names
            startActivity(Intent(this, TypicalGroupsActivity::class.java))
        }
    }
}
