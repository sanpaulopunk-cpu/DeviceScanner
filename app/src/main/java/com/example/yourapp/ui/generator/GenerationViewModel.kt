class GenerationViewModel : ViewModel() {

    // MutableStateFlow для хранения сгенерированного Section
    private val _generatedSection = MutableStateFlow<Section?>(null)
    val generatedSection: StateFlow<Section?> = _generatedSection

    // Функция для запуска генерации
    fun startGeneration(
        params: GenerationParams,
        zoneTemplate: String,
        ppcNames: List<String>
    ) {
        viewModelScope.launch {
            try {
                val result = SectionGenerator.generate(params, zoneTemplate, ppcNames)
                _generatedSection.value = result
            } catch (e: Exception) {
                // Обработка ошибок генерации
                e.printStackTrace()
            }
        }
    }
}
