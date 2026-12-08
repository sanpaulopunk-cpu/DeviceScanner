package com.example.devicescanner.data.printer

import android.content.Context

// Части наклейки в автоматизированном режиме
enum class LabelPart(val name: String) {
    SLOT("Слот"),
    TYPE_USO("Тип УСО"),
    GROUP_USO("Группа УСО"),
    SERVICE_NUMBER("Служебный номер ППК"),
    QR_SERIAL("QR серийного номера"),
    QR_HEX("QR hex"),
    SERIAL("Серийный номер"),
    USER_SIGNATURE("Пользовательская подпись")
}

class LabelSettings(context: Context) {
    // Реализация методов
}
