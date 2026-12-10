package com.example.devicescanner.data

// Естественное сравнение имён: цифровые куски сравниваются как числа,
// поэтому «ППК-2» < «ППК-10» < «ППК-100». Нецифровые куски — без учёта регистра
fun naturalCompare(a: String, b: String): Int {
    val re = Regex("\\d+|\\D+")
    val ta = re.findAll(a).map { it.value }.toList()
    val tb = re.findAll(b).map { it.value }.toList()
    for (k in 0 until minOf(ta.size, tb.size)) {
        val x = ta[k]; val y = tb[k]
        val cmp = if (x[0].isDigit() && y[0].isDigit()) {
            // Числа до 9 знаков сравниваем как Int, сверх — как строки
            val ix = x.toIntOrNull()
            val iy = y.toIntOrNull()
            if (ix != null && iy != null) ix.compareTo(iy)
            else x.length.compareTo(y.length).takeIf { it != 0 }
                ?: x.compareTo(y)
        } else {
            x.lowercase().compareTo(y.lowercase())
        }
        if (cmp != 0) return cmp
    }
    return ta.size.compareTo(tb.size)
}
