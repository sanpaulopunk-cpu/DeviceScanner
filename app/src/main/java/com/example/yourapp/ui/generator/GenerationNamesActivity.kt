class GenerationNamesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGenerationNamesBinding
    private lateinit var adapter: PPCAdapter
    private val viewModel: GenerationViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGenerationNamesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Получаем параметры с предыдущего экрана
        val params = intent.getSerializableExtra("GENERATION_PARAMS") as GenerationParams

        // Инициализируем таблицу ППК (как раньше)
        adapter = PPCAdapter()
        binding.rvPPCs.layoutManager = LinearLayoutManager(this)
        binding.rvPPCs.adapter = adapter
        val ppcList = mutableListOf<PPC>()
        for (i in 1..5) {
            ppcList.add(PPC(id = "PPC_$i", name = ""))
        }
        adapter.submitList(ppcList)

        // Обработчик кнопки Сгенерировать
        binding.btnGenerate.setOnClickListener {
            val zoneTemplate = binding.etZoneTemplate.text.toString()
            val ppcNames = adapter.currentList.map { it.name }
            // Запускаем генерацию через ViewModel
            viewModel.startGeneration(params, zoneTemplate, ppcNames)
            // Наблюдаем за результатом
            lifecycleScope.launch {
                viewModel.generatedSection.collect { section ->
                    if (section != null) {
                        // Переходим к таблице слотов с результатом
                        val intent = Intent(this@GenerationNamesActivity, SlotTableActivity::class.java)
        intent.putExtra("SECTION_DATA", section as Serializable)
        startActivity(intent)
    }
}
}
}
