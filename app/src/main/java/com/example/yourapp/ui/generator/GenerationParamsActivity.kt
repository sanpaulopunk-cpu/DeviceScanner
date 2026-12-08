package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.R
import com.example.yourapp.data.models.GenerationParams

class GenerationParamsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_generation_params)

        val etFloors = findViewById<EditText>(R.id.etFloors)
        val etExclusions = findViewById<EditText>(R.id.etExclusions)
        val etGroups = findViewById<EditText>(R.id.etGroups)
        val etFirstFlat = findViewById<EditText>(R.id.etFirstFlat)
        val spinner = findViewById<Spinner>(R.id.spinnerZoneDistribution)

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            listOf("равномерное", "по шаблону")
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = adapter

        findViewById<Button>(R.id.btnNext).setOnClickListener {
            val params = GenerationParams(
                floors = etFloors.text.toString(),
                exclusions = etExclusions.text.toString(),
                groups = etGroups.text.toString().toIntOrNull() ?: 32,
                firstFlat = etFirstFlat.text.toString().toIntOrNull() ?: 1,
                zoneDistribution = spinner.selectedItem.toString()
            )
            val intent = Intent(this, GenerationNamesActivity::class.java)
            intent.putExtra("GENERATION_PARAMS", params)
            startActivity(intent)
        }
    }
}
