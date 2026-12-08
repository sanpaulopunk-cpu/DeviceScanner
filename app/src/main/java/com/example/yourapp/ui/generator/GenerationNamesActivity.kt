app/src/main/java/com/example/yourapp/ui/generator/GenerationNamesActivity.ktclass GenerationNamesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGenerationNamesBinding
    private lateinit var adapter: PPCAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGenerationNamesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Получаем параметры с предыдущего экрана
        val params = intent.getSerializableExtra("GENERATION_PARAMS") as GenerationParams

        // Инициализируем таблицу ППК
        adapter = PPCAdapter()
        binding.rvPPCs.layoutManager = LinearLayoutManager(this)
        binding.rvPPCs.adapter = adapter
        // Добавляем 5 пустых ППК для начала
        val ppcList = mutableListOf<PPC>()
        for (i in 1..5) {
            ppcList.add(PPC(id = "PPC_$i", name = ""))
        }
        adapter.submitList(ppcList)

        // Обработчик кнопки Сгенерировать
        binding.btnGenerate.setOnClickListener {
            val zoneTemplate = binding.etZoneTemplate.text.toString()
            val ppcNames = adapter.currentList.map { it.name }
            // Вызываем генератор
            val result = SectionGenerator.generate(params, zoneTemplate, ppcNames)
            // Сохраняем результат в ViewModel
            // TODO: реализация ViewModel
            // Переходим к таблице слотов
            val intent = Intent(this, SlotTableActivity::class.java)
            startActivity(intent)
        }
    }
}
