package com.example.yourapp.ui.generator

import android.content.Intent
import android.os.Bundle
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import com.example.yourapp.data.models.GenerationParams
import com.example.yourapp.databinding.ActivityGenerationParamsBinding

class GenerationParamsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGenerationParamsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGenerationParamsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            listOf("равномерное", "по шаблону")
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerZoneDistribution.adapter = adapter

        binding.btnNext.setOnClickListener {
            val params = GenerationParams(
                floors = binding.etFloors.text.toString(),
                exclusions = binding.etExclusions.text.toString(),
                groups = binding.etGroups.text.toString().toIntOrNull() ?: 32,
                firstFlat = binding.etFirstFlat.text.toString().toIntOrNull() ?: 1,
                zoneDistribution = binding.spinnerZoneDistribution.selectedItem.toString()
            )

            val intent = Intent(this, GenerationNamesActivity::class.java)
            intent.putExtra("GENERATION_PARAMS", params)
            startActivity(intent)
        }
    }
}
