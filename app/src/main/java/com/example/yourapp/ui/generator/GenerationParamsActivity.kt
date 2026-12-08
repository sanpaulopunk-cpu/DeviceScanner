package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.models.GenerationParams

class GenerationParamsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_params)

        val etFloors = findViewById<EditText>(R.id.etFloors)
        val etExclusions = findViewById<EditText>(R.id.etExclusions)
        val etFlatsTypical = findViewById<EditText>(R.id.etFlatsTypical)
        val etFlatsException = findViewById<EditText>(R.id.etFlatsException)
        val etTypicalGroups = findViewById<EditText>(R.id.etTypicalGroups)
        val etFirstFlat = findViewById<EditText>(R.id.etFirstFlat)

        findViewById<Button>(R.id.btnNext).setOnClickListener {
            val typical = etTypicalGroups.text.toString().toIntOrNull() ?: 0
            val flats = etFlatsTypical.text.toString().toIntOrNull() ?: 0
            if (typical <= 0 || flats <= 0) {
                Toast.makeText(this, "Заполните типовые группы и квартиры на этаже", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (typical + flats > 32) {
                Toast.makeText(
                    this,
                    "Типовые группы ($typical) + квартир на этаже ($flats) = ${typical + flats}. Максимум 32",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            WizardState.jkName = intent.getStringExtra("JK_NAME") ?: ""
            WizardState.params = GenerationParams(
                floors = etFloors.text.toString(),
                exclusions = etExclusions.text.toString(),
                flatsPerTypicalFloor = flats,
                flatsPerExceptionFloors = etFlatsException.text.toString(),
                typicalGroups = typical,
                firstFlat = etFirstFlat.text.toString().toIntOrNull() ?: 1
            )
            startActivity(Intent(this, GenerationNamesActivity::class.java))
        }
    }
}
