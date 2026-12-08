class GenerationParamsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGenerationParamsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGenerationParamsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Заполняем Spinner вариантами
        val adapter = ArrayAdapter.createFromResource(
            this,
            arrayOf("равномерное", "по шаблону"),
            android.R.layout.simple_spinner_item
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerZoneDistribution.adapter = adapter


        // Обработчик кнопки Далее
        binding.btnNext.setOnClickListener {
            val params = GenerationParams(
                floors = binding.etFloors.text.toString(),
                exclusions = binding.etExclusions.text.toString(),
                groups = binding.etGroups.text.toString().toIntOrNull() ?: 32,
                firstFlat = binding.etFirstFlat.text.toString().toIntOrNull() ?: 1,
                zoneDistribution = binding.spinnerZoneDistribution.selectedItem.toString()
            )
            // Передаём параметры на следующий экран
            val intent = Intent(this, GenerationNamesActivity::class.java)
            intent.putExtra("GENERATION_PARAMS", params)
            startActivity(intent)
        }
    }
}
