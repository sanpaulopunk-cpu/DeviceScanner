package com.example.devicescanner.ui

// ─── Импорты ────────────────────────────────────────────────────────────────
// Сетевой блок: привязка соединения к конкретному Wi-Fi сети прибора
// через ConnectivityManager (только Android 10+ — см. проверку версии ниже).
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.devicescanner.data.DeviceTypes
import com.example.devicescanner.data.FillReport
import com.example.devicescanner.data.KnownNetworks
import com.example.devicescanner.data.KeepAlive
import com.example.devicescanner.data.PpkNetwork
import com.example.devicescanner.data.UsoConfigWriter
import com.example.devicescanner.data.UsoEntry
import android.os.Handler
import android.os.Looper
import com.example.devicescanner.data.CurrentWifi
import java.io.File

/**
 * Экран выбора таблицы для заливки: ЖК/Дом → ППК/КС → подтверждение → заливка.
 * Читает таблицы приложения напрямую (CSV), без промежуточных файлов.
 * HEX частей блоков АМР-4 вычисляется от HEX базы; если в таблице пуст
 * и сама база — HEX берётся с сайта по её производственному серийнику.
 *
 * Правки по ревью 21.12:
 *  — P0-3: в окне подтверждения явно перечислено, что сотрётся на слотах;
 *  — P1: повторное onAvailable больше не запускает заливку второй раз —
 *    заливка защищена флагом fillStarted. Раннюю версию «снимаем колбэк сразу
 *    после первого срабатывания» отменили (фикс 23.12): снятие регистрации
 *    освобождало сеть WifiNetworkSpecifier, и соединение с прибором рвалось
 *    посреди заливки (EPERM / Software caused connection abort).
 *  — P1: неполный набор HEX останавливает заливку со списком пропущенных
 *    строк, вместо «краткого уведомления и записи дальше»;
 *  — P1: тип устройства определяется ТОЛЬКО по заводскому серийнику —
 *    HEX больше не подставляется вместо серийника (см. devTypeFor);
 *  — итог заливки показывается по отчёту писателя (FillReport):
 *    зелёный только при полном подтверждении, красный со списком отказов.
 *  — фикс 23.12: сырой журнал обмена WebSocket пишется в ws_log.txt
 *    (диагностика прибора: отказ в записи первой служебной команды).
 *  — фикс 23.12: двойное окно об одном отказе («Ошибка заливки» поверх
 *    «Заливка НЕ завершена») убрано — ошибка показывается, только если
 *    отчёт ещё не пришёл.
 *
 * Keep-alive (гипотеза 23.12: AP прибора умирает через ~5 минут бездействия):
 *  — экран выбора таблицы — главный источник «бездействия»: пользователь
 *    листает ЖК/Дома и таблицы по много минут, и в прибор не летит ни
 *    одного пакета;
 *  — KeepAlive раз в минуту шлёт безобидное чтение на адрес прибора —
 *    точка доступа не засыпает;
 *  — ПЕРЕД заливкой keep-alive останавливается (шина RS-485 одна,
 *    рабочая сессия без конкурентов), ПОСЛЕ отчёта — включается обратно.
 */
class PpkPickActivity : AppCompatActivity() {

    private lateinit var listContainer: LinearLayout

    /**
     * Предохранитель от повторного запуска заливки (P1 ревью).
     * Android может доставить событие доступности сети дважды; без флага
     * каждый запуск собирал бы нового писателя поверх работающего.
     * Ставится в true при первом заходе в write(); сбрасывается, когда
     * пользователю снова разрешено повторить заливку руками.
     */
    private var fillStarted = false

    /** Признак «итоговый отчёт уже показан». Если отчёт писателя пришёл,
     *  он уже показал итог — второе окно об ошибке не нужно (фикс 23.12). */
    private var reportShown = false

    /** Ссылка на активный колбэк запроса сети в reconnect(). Снимаем
     *  ПРЕДЫДУЩУЮ регистрацию перед новым запросом — и только там.
     *  Снимать колбэк в onAvailable нельзя (регресс P1 от 21.12): сеть
     *  запроса WifiNetworkSpecifier живёт, пока жив запрос, и её
     *  освобождение рвало соединение с прибором посреди заливки. */
    private var reconnectCb: ConnectivityManager.NetworkCallback? = null

    /** Keep-alive точки доступа прибора. Живёт всё время экрана,
