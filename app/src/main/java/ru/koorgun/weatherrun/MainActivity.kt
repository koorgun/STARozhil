package ru.koorgun.weatherrun

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.ProgressDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import ru.koorgun.weatherrun.data.AppSettingsStore
import ru.koorgun.weatherrun.data.ClimateDatabase
import ru.koorgun.weatherrun.data.LocationStore
import ru.koorgun.weatherrun.data.LocalDataRepository
import ru.koorgun.weatherrun.data.MeteostatPointRepository
import ru.koorgun.weatherrun.data.NotificationSettingsStore
import ru.koorgun.weatherrun.data.SavedLocation
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var dateLabel: TextView
    private lateinit var weekdayLabel: TextView
    private lateinit var screenGestureDetector: GestureDetector
    private lateinit var dataPanel: LinearLayout
    private lateinit var periodLabel: TextView
    private lateinit var locationLabel: TextView
    private lateinit var stats: LinearLayout
    private lateinit var solarStats: LinearLayout
    private lateinit var locationStore: LocationStore
    private lateinit var dataRepository: LocalDataRepository
    private lateinit var appSettings: AppSettingsStore
    private lateinit var notificationSettings: NotificationSettingsStore
    private val solarExecutor = Executors.newSingleThreadExecutor()
    private val dataExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var selectedDate: LocalDate = LocalDate.now()
    private var currentLocation: SavedLocation? = null
    private var climate: ClimateDatabase? = null
    private var downloadDialog: ProgressDialog? = null
    private var gpsManager: LocationManager? = null
    private var gpsListener: LocationListener? = null
    private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale("ru"))

    private val gpsTimeout = Runnable {
        gpsListener?.let { listener -> gpsManager?.removeUpdates(listener) }
        gpsListener = null
        Toast.makeText(this, "Не удалось получить координаты. Проверьте доступ к геолокации.", Toast.LENGTH_LONG).show()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::screenGestureDetector.isInitialized) screenGestureDetector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        locationStore = LocationStore(this)
        locationStore.initialize()
        dataRepository = LocalDataRepository(this)
        appSettings = AppSettingsStore(this)
        notificationSettings = NotificationSettingsStore(this)
        currentLocation = locationStore.current()
        loadCurrentClimate()
        selectedDate = savedInstanceState?.getString(STATE_DATE)?.let(LocalDate::parse) ?: LocalDate.now()
        render()
        if (currentLocation?.climateFile == null && currentLocation?.source != "default") {
            Toast.makeText(this, "Для этой точки климатическая база ещё не загружена.", Toast.LENGTH_LONG).show()
        }
        if (notificationSettings.enabled) DailyNotificationScheduler.schedule(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_DATE, selectedDate.toString())
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (::appSettings.isInitialized) maybePromptAnnualUpdate()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(gpsTimeout)
        gpsListener?.let { gpsManager?.removeUpdates(it) }
        solarExecutor.shutdownNow()
        dataExecutor.shutdownNow()
        downloadDialog?.dismiss()
        super.onDestroy()
    }

    private fun loadCurrentClimate() {
        climate = currentLocation?.climateFile?.let { path ->
            runCatching { dataRepository.loadClimate(path) }.getOrNull()
        }
    }

    private fun render() {
        val appBackground = Color.rgb(241, 245, 249)
        val systemBarBlue = Color.rgb(17, 38, 65)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.decorView.windowInsetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
        }
        val scroll = ScrollView(this).apply { addView(page) }
        val root = FrameLayout(this).apply { setBackgroundColor(appBackground) }
        val topFade = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(systemBarBlue, Color.rgb(104, 124, 145), appBackground)
            )
            isClickable = false
        }
        val bottomFade = View(this).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(systemBarBlue, Color.rgb(104, 124, 145), appBackground)
            )
            isClickable = false
        }
        root.addView(topFade, FrameLayout.LayoutParams(-1, dp(180), Gravity.TOP))
        root.addView(bottomFade, FrameLayout.LayoutParams(-1, dp(180), Gravity.BOTTOM))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        @Suppress("DEPRECATION")
        root.setOnApplyWindowInsetsListener { view, insets ->
            val insetLeft: Int
            val insetTop: Int
            val insetRight: Int
            val insetBottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                insetLeft = bars.left
                insetTop = bars.top
                insetRight = bars.right
                insetBottom = bars.bottom
            } else {
                insetLeft = insets.systemWindowInsetLeft
                insetTop = insets.systemWindowInsetTop
                insetRight = insets.systemWindowInsetRight
                insetBottom = insets.systemWindowInsetBottom
            }
            page.setPadding(
                dp(20) + insetLeft,
                dp(18) + insetTop,
                dp(20) + insetRight,
                dp(24) + insetBottom
            )
            val halfWidth = (view.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / 2
            topFade.layoutParams = (topFade.layoutParams as FrameLayout.LayoutParams).apply {
                height = insetTop + halfWidth
            }
            bottomFade.layoutParams = (bottomFade.layoutParams as FrameLayout.LayoutParams).apply {
                height = insetBottom + halfWidth
            }
            insets
        }
        root.requestApplyInsets()

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        locationLabel = TextView(this).apply {
            textSize = 22f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 2
        }
        titleRow.addView(locationLabel, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(TextView(this).apply {
            text = "☰"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), 0, dp(8), 0)
            contentDescription = "Меню приложения"
            setOnClickListener { openLocationMenu(this) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        page.addView(titleRow)

        val dateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(4))
        }
        dateLabel = TextView(this).apply {
            textSize = 19f
            setTextColor(Color.rgb(24, 52, 83))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        weekdayLabel = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.rgb(92, 105, 118))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val dateStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(dateLabel, LinearLayout.LayoutParams(-1, -2))
            addView(weekdayLabel, LinearLayout.LayoutParams(-1, -2))
        }
        screenGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (kotlin.math.abs(dx) < dp(56) ||
                    kotlin.math.abs(dx) < kotlin.math.abs(dy) * 1.25f ||
                    kotlin.math.abs(velocityX) < dp(180)
                ) return false
                animateDateChange(if (dx < 0) 1L else -1L)
                return true
            }
        })
        dateRow.addView(dateStack, LinearLayout.LayoutParams(0, dp(58), 1f))
        dateRow.addView(Button(this).apply {
            text = "Выбрать дату"
            textSize = 13f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(42, 91, 135))
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { chooseDate() }
        }, LinearLayout.LayoutParams(-2, dp(42)))
        page.addView(dateRow)

        periodLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.DKGRAY)
            setPadding(dp(2), dp(4), 0, dp(12))
        }
        page.addView(periodLabel)

        stats = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        solarStats = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dataPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(stats)
            addView(solarStats)
            addView(TextView(this@MainActivity).apply {
                text = "Показаны средние значения и экстремумы за 30 полных календарных лет. Это климатическая статистика, не прогноз погоды. Источник данных: Meteostat, CC BY 4.0; данные обработаны приложением STARожил."
                textSize = 12f
                setTextColor(Color.GRAY)
                setPadding(0, dp(18), 0, 0)
            })
        }
        page.addView(dataPanel)
        refreshHeader()
        updateStats()
    }

    private fun refreshHeader() {
        val selected = currentLocation
        locationLabel.text = selected?.displayName ?: "Точка не выбрана"
        periodLabel.text = climate?.let {
            val start = runCatching { LocalDate.parse(it.startDate).format(dateFormat) }.getOrDefault(it.startDate)
            val end = runCatching { LocalDate.parse(it.endDate).format(dateFormat) }.getOrDefault(it.endDate)
            "Климатическая статистика • $start — $end"
        } ?: "Климатическая база не загружена"
        dateLabel.text = selectedDate.format(dateFormat)
        weekdayLabel.text = selectedDate.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale("ru"))
            .lowercase(Locale("ru"))
    }

    private fun chooseDate() {
        DatePickerDialog(this, { _, year, month, day ->
            selectedDate = LocalDate.of(year, month + 1, day)
            updateStats()
        }, selectedDate.year, selectedDate.monthValue - 1, selectedDate.dayOfMonth).show()
    }

    private fun animateDateChange(dayStep: Long) {
        if (!::dataPanel.isInitialized || dataPanel.width <= 0) {
            selectedDate = selectedDate.plusDays(dayStep)
            updateStats()
            return
        }
        val outgoingDirection = if (dayStep > 0) -1f else 1f
        val distance = dataPanel.width.toFloat() * 0.35f
        dataPanel.animate().cancel()
        dataPanel.animate()
            .translationX(outgoingDirection * distance)
            .alpha(0.72f)
            .setDuration(120)
            .withEndAction {
                selectedDate = selectedDate.plusDays(dayStep)
                updateStats()
                dataPanel.translationX = -outgoingDirection * distance
                dataPanel.alpha = 0.72f
                dataPanel.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(210)
                    .start()
            }
            .start()
    }

    private fun updateStats() {
        refreshHeader()
        stats.removeAllViews()
        solarStats.removeAllViews()
        val selected = currentLocation
        if (selected == null) {
            addSection("Сохранённых точек нет. Добавьте город, задайте координаты или определите место по GPS.")
            return
        }

        val database = climate
        if (database == null) {
            addSection("Для этой точки нет климатической базы. После добавления точки приложение загружает наблюдения Meteostat за 30 полных лет.")
        } else {
            val day = database.day(selectedDate.monthValue, selectedDate.dayOfMonth)
            if (day == null) {
                addSection("Для этой даты нет записи в климатической базе.")
            } else {
                addValue("Средняя минимальная температура", temperature(day.tminMeanC), "Учтено лет: ${day.tminYears}")
                addValue("Средняя максимальная температура", temperature(day.tmaxMeanC), "Учтено лет: ${day.tmaxYears}")
                addValue("Абсолютный минимум", extreme(day.recordMinC, day.recordMinYear))
                addValue("Абсолютный максимум", extreme(day.recordMaxC, day.recordMaxYear))
                addValue(
                    "Средние осадки",
                    day.precipitationMeanMm?.let { String.format(Locale("ru"), "%.1f мм", it) } ?: "Нет данных",
                    "Учтено лет: ${day.precipitationYears}"
                )
            }
        }

        addSectionTo(solarStats, "Рассчитываются восход, закат и продолжительность дня…")
        val requestedDate = selectedDate
        val latitude = selected.latitude
        val longitude = selected.longitude
        solarExecutor.execute {
            val sun = SolarCalculator.forPoint(latitude, longitude, requestedDate)
            runOnUiThread {
                if (!isFinishing && currentLocation?.id == selected.id && selectedDate == requestedDate) {
                    solarStats.removeAllViews()
                    if (sun == null) {
                        addSectionTo(solarStats, "Солнечные показатели недоступны: не удалось определить часовой пояс или время события.")
                    } else {
                        addValue("Восход", sun.sunrise, target = solarStats)
                        addValue("Закат", sun.sunset, target = solarStats)
                        addValue("Продолжительность дня", sun.dayLength, target = solarStats)
                        addValue("Изменение к предыдущему дню", sun.change, target = solarStats)
                    }
                }
            }
        }
    }

    private fun openLocationMenu(anchor: TextView) {
        val popup = PopupMenu(this, anchor)
        if (Build.VERSION.SDK_INT >= 28) popup.menu.setGroupDividerEnabled(true)
        val locations = locationStore.all()
        val primaryId = locationStore.primaryId()
        locations.forEachIndexed { index, location ->
            val label = location.displayName + if (location.id == primaryId) "  • основная" else ""
            popup.menu.add(0, 1000 + index, index, label)
        }
        val actionsOrder = locations.size
        popup.menu.add(1, 2001, actionsOrder, "Добавить город из списка")
        popup.menu.add(1, 2002, actionsOrder + 1, "Ввести координаты")
        popup.menu.add(1, 2003, actionsOrder + 2, "Определить по GPS")
        popup.menu.add(2, 3001, actionsOrder + 3, "Управление точками")
        popup.menu.add(3, 4001, actionsOrder + 4, "Уведомления")
        popup.setOnMenuItemClickListener { item ->
            when {
                item.groupId == 0 -> selectLocation(locations[item.itemId - 1000])
                item.itemId == 2001 -> chooseCity()
                item.itemId == 2002 -> showManualCoordinates()
                item.itemId == 2003 -> requestGpsLocation()
                item.itemId == 3001 -> manageLocations()
                item.itemId == 4001 -> showNotificationSettings()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun selectLocation(location: SavedLocation) {
        locationStore.setCurrent(location.id)
        currentLocation = locationStore.current()
        loadCurrentClimate()
        render()
        if (climate == null && location.source != "default") {
            AlertDialog.Builder(this)
                .setMessage("Для этой точки климатическая база ещё не загружена.")
                .setPositiveButton("Загрузить") { _, _ -> startClimateDownload(location) }
                .setNegativeButton("Позже", null)
                .show()
        } else {
            checkStaleReminder(location)
        }
    }

    private fun chooseCity() {
        val cities = dataRepository.loadCities()
        AlertDialog.Builder(this)
            .setTitle("Города России")
            .setItems(cities.map { it.displayName }.toTypedArray()) { _, which ->
                val city = cities[which]
                AlertDialog.Builder(this)
                    .setTitle(city.displayName)
                    .setMessage("Координаты относятся к точке города и могут быть менее точными, чем координаты, заданные вручную или полученные по GPS.")
                    .setPositiveButton("Добавить") { _, _ ->
                        addLocation(city.name, city.region, city.latitude, city.longitude, "city")
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showManualCoordinates() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val name = EditText(this).apply {
            hint = "Название точки"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
        }
        form.addView(name)
        form.addView(fieldLabel("Широта"))
        val latDegrees = numberField("Градусы")
        val latMinutes = numberField("Минуты")
        val latHemisphere = hemisphereSpinner(listOf("Север (N)", "Юг (S)"))
        form.addView(coordinateRow(latDegrees, latMinutes, latHemisphere))
        form.addView(fieldLabel("Долгота"))
        val lonDegrees = numberField("Градусы")
        val lonMinutes = numberField("Минуты")
        val lonHemisphere = hemisphereSpinner(listOf("Восток (E)", "Запад (W)"))
        form.addView(coordinateRow(lonDegrees, lonMinutes, lonHemisphere))

        val dialog = AlertDialog.Builder(this)
            .setTitle("Новая точка")
            .setView(form)
            .setPositiveButton("Добавить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val nameText = name.text.toString().trim()
                val latD = latDegrees.text.toString().toIntOrNull()
                val latM = latMinutes.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
                val lonD = lonDegrees.text.toString().toIntOrNull()
                val lonM = lonMinutes.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
                val validLat = latD != null && latD in 0..90 && latM >= 0.0 && latM < 60.0 && (latD < 90 || latM == 0.0)
                val validLon = lonD != null && lonD in 0..180 && lonM >= 0.0 && lonM < 60.0 && (lonD < 180 || lonM == 0.0)
                if (nameText.isBlank() || !validLat || !validLon) {
                    Toast.makeText(this, "Проверьте название, градусы и минуты координат.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val latitude = (latD!! + latM / 60.0) * if (latHemisphere.selectedItemPosition == 0) 1 else -1
                val longitude = (lonD!! + lonM / 60.0) * if (lonHemisphere.selectedItemPosition == 0) 1 else -1
                dialog.dismiss()
                addLocation(nameText, null, latitude, longitude, "manual")
            }
        }
        dialog.show()
    }

    private fun numberField(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        setSingleLine(true)
    }

    private fun hemisphereSpinner(items: List<String>): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, items).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun coordinateRow(degrees: EditText, minutes: EditText, hemisphere: Spinner): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(degrees, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(minutes, LinearLayout.LayoutParams(0, dp(52), 1f))
            addView(hemisphere, LinearLayout.LayoutParams(0, dp(52), 1.25f))
        }

    private fun fieldLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.DKGRAY)
        setPadding(0, dp(12), 0, 0)
    }

    private fun requestGpsLocation() {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQUEST_LOCATION
            )
            return
        }
        captureGpsLocation(fine)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION) {
            val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (fine || coarse) captureGpsLocation(fine)
            else Toast.makeText(this, "Разрешение на геолокацию не предоставлено.", Toast.LENGTH_LONG).show()
        } else if (requestCode == REQUEST_NOTIFICATIONS) {
            val granted = Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                notificationSettings.enabled = true
                DailyNotificationScheduler.schedule(this)
                Toast.makeText(this, "Ежедневные уведомления включены.", Toast.LENGTH_SHORT).show()
            } else {
                notificationSettings.enabled = false
                DailyNotificationScheduler.cancel(this)
                Toast.makeText(this, "Разрешение на уведомления не предоставлено.", Toast.LENGTH_LONG).show()
            }
        }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private fun captureGpsLocation(fine: Boolean) {
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        gpsManager = manager
        val providers = if (fine) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            else listOf(LocationManager.NETWORK_PROVIDER)
        val enabled = providers.filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
        if (enabled.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage("Включите геолокацию в настройках смартфона и повторите попытку.")
                .setPositiveButton("ОК", null)
                .show()
            return
        }
        val lastKnown = enabled.mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
        }.filter { System.currentTimeMillis() - it.time < 2 * 60 * 1000L }
            .minByOrNull { it.accuracy }
        if (lastKnown != null) {
            acceptGpsLocation(lastKnown)
            return
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                manager.removeUpdates(this)
                mainHandler.removeCallbacks(gpsTimeout)
                gpsListener = null
                acceptGpsLocation(location)
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Suppress("DEPRECATION")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        gpsListener = listener
        try {
            enabled.forEach { provider -> manager.requestSingleUpdate(provider, listener, Looper.getMainLooper()) }
            mainHandler.postDelayed(gpsTimeout, 30_000L)
            Toast.makeText(this, "Определяю координаты…", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, "Нет разрешения на геолокацию.", Toast.LENGTH_LONG).show()
        }
    }

    private fun acceptGpsLocation(location: Location) {
        addLocation(locationStore.nextGpsName(), null, location.latitude, location.longitude, "gps")
    }

    private fun addLocation(name: String, region: String?, latitude: Double, longitude: Double, source: String) {
        val location = SavedLocation(
            UUID.randomUUID().toString().replace("-", ""),
            name, region, latitude, longitude, null, source
        )
        locationStore.add(location)
        locationStore.setCurrent(location.id)
        if (notificationSettings.enabled) DailyNotificationScheduler.schedule(this)
        currentLocation = location
        climate = null
        render()
        startClimateDownload(location)
    }

    private fun startClimateDownload(
        location: SavedLocation,
        forceRefresh: Boolean = false,
        startYearOverride: Int? = null,
        endYearOverride: Int? = null,
        onFinished: ((Boolean) -> Unit)? = null
    ) {
        if (downloadDialog?.isShowing == true) {
            Toast.makeText(this, "Загрузка другой климатической базы уже выполняется.", Toast.LENGTH_LONG).show()
            onFinished?.invoke(false)
            return
        }
        downloadDialog = ProgressDialog.show(
            this, "Климатическая база",
            "Загружаю наблюдения Meteostat за 30 полных лет. Это может занять несколько минут.",
            true, false
        )
        val startedAt = System.currentTimeMillis()
        dataExecutor.execute {
            val endYear = endYearOverride ?: (LocalDate.now().year - 1)
            val startYear = startYearOverride ?: (endYear - 29)
            val result = runCatching {
                // The static Meteostat station inventory is bundled into the APK.
                // Seed the app cache from the packaged asset; never fetch this large file on-device.
                val stationInventory = File(filesDir, "meteostat/stations/slim.csv.gz")
                if (!stationInventory.isFile || stationInventory.length() == 0L) {
                    stationInventory.parentFile?.mkdirs()
                    assets.open("meteostat/stations/slim.csv.gz.bin").use { input ->
                        stationInventory.outputStream().buffered().use { output -> input.copyTo(output) }
                    }
                }
                MeteostatPointRepository(filesDir).build(
                    location.id, location.name, location.region,
                    location.latitude, location.longitude,
                    startYear, endYear, altitudeMeters = null, forceRefresh = forceRefresh
                )
            }
            val elapsed = System.currentTimeMillis() - startedAt
            runOnUiThread {
                downloadDialog?.dismiss()
                downloadDialog = null
                result.onSuccess { built ->
                    val path = "climate/${location.id}.json"
                    locationStore.setClimateFile(location.id, path)
                    appSettings.saveTransferStats(location.id, built.downloadedBytes, elapsed)
                    if (currentLocation?.id == location.id) {
                        currentLocation = locationStore.current()
                        loadCurrentClimate()
                        render()
                    }
                    val megabytes = String.format(Locale("ru"), "%.2f МБ", built.downloadedBytes / 1024.0 / 1024.0)
                    val seconds = String.format(Locale("ru"), "%.0f с", elapsed / 1000.0)
                    Toast.makeText(this, "База готова. Станций: ${built.stationIds.size}, загрузка: $megabytes, время: $seconds.", Toast.LENGTH_LONG).show()
                    onFinished?.invoke(true)
                }.onFailure { error ->
                    if (onFinished != null) {
                        Toast.makeText(this, "Не обновлена точка «${location.name}»: ${error.message ?: "ошибка загрузки"}", Toast.LENGTH_LONG).show()
                        onFinished.invoke(false)
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Не удалось загрузить климатическую базу")
                            .setMessage(error.message ?: "Проверьте подключение к интернету и повторите попытку в управлении точками.")
                            .setPositiveButton("ОК", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun databaseEndYear(location: SavedLocation): Int? =
        location.climateFile?.let { path ->
            runCatching { dataRepository.loadClimate(path).endDate.take(4).toInt() }.getOrNull()
        }

    private fun isClimateStale(location: SavedLocation): Boolean {
        val endYear = databaseEndYear(location) ?: return false
        return endYear < LocalDate.now().year - 1
    }

    private fun staleLocations(): List<SavedLocation> = locationStore.all().filter { isClimateStale(it) }

    private fun estimateUpdateText(locations: List<SavedLocation>): String {
        val known = locations.filter {
            appSettings.lastTransferBytes(it.id) > 0L && appSettings.lastTransferMillis(it.id) > 0L
        }
        if (known.isEmpty()) {
            return "Для этих точек ещё нет истории загрузок. Фактический объём и время будут показаны после обновления."
        }
        val bytes = known.sumOf { appSettings.lastTransferBytes(it.id) }
        val millis = known.sumOf { appSettings.lastTransferMillis(it.id) }
        val mb = String.format(Locale("ru"), "%.2f МБ", bytes / 1024.0 / 1024.0)
        val minutes = String.format(Locale("ru"), "%.1f мин", millis / 60_000.0)
        val prefix = if (known.size == locations.size) "По предыдущим загрузкам" else "По истории для ${known.size} из ${locations.size} точек"
        return "$prefix: около $mb и $minutes."
    }

    private fun maybePromptAnnualUpdate() {
        val today = LocalDate.now()
        if (today.dayOfYear <= 8) return
        val year = today.year
        if (appSettings.annualPromptYear == year || appSettings.annualDeclinedYear == year) return
        val stale = staleLocations()
        if (stale.isEmpty()) {
            appSettings.annualPromptYear = year
            return
        }
        appSettings.annualPromptYear = year
        val current = currentLocation
        val estimate = buildString {
            append("Все устаревшие точки: ${estimateUpdateText(stale)}")
            if (current != null && stale.any { it.id == current.id }) {
                append("\nТолько текущая точка: ${estimateUpdateText(listOf(current))}")
            }
        }
        val message = "С 9 января можно сдвинуть 30-летний период на год. Наблюдения за прошлый год могут публиковаться с задержкой; поздние исправления можно получить командой «Перепроверить статистику». Обновить климатические базы?\n\n$estimate"
        val builder = AlertDialog.Builder(this)
            .setTitle("Погодные данные за прошлый год")
            .setMessage(message)
            .setPositiveButton("Обновить все точки") { _, _ ->
                appSettings.currentOnlyUpdateYear = 0
                updateAllStaleLocations(stale)
            }
            .setNegativeButton("Не сейчас") { _, _ ->
                appSettings.annualDeclinedYear = year
            }
        if (current != null && stale.any { it.id == current.id }) {
            builder.setNeutralButton("Только текущую") { _, _ ->
                appSettings.currentOnlyUpdateYear = 0
                startClimateDownload(current, forceRefresh = true, onFinished = { success ->
                    if (success) appSettings.currentOnlyUpdateYear = year
                })
            }
        }
        builder.setCancelable(false).show()
    }

    private fun confirmUpdateAll(locations: List<SavedLocation>) {
        AlertDialog.Builder(this)
            .setTitle("Обновить все устаревшие базы?")
            .setMessage("Точки будут обновляться по очереди. Старые базы сохраняются, если загрузка новой завершится ошибкой.\n\n${estimateUpdateText(locations)}")
            .setPositiveButton("Начать") { _, _ ->
                updateAllStaleLocations(locations)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun updateAllStaleLocations(locations: List<SavedLocation>) {
        if (locations.isEmpty()) return
        appSettings.currentOnlyUpdateYear = 0
        updateAllNext(locations, 0, 0)
    }

    private fun updateAllNext(locations: List<SavedLocation>, index: Int, failed: Int) {
        if (index >= locations.size) {
            val message = if (failed == 0) "Обновление всех точек завершено."
                else "Обновление завершено. Не удалось обновить точек: $failed."
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            return
        }
        val location = locations[index]
        startClimateDownload(location, forceRefresh = true, onFinished = { success ->
            updateAllNext(locations, index + 1, failed + if (success) 0 else 1)
        })
    }

    private fun checkStaleReminder(location: SavedLocation) {
        val year = LocalDate.now().year
        if (appSettings.currentOnlyUpdateYear != year || appSettings.annualDeclinedYear == year) return
        if (!isClimateStale(location) || appSettings.reminderYear(location.id) == year) return
        if (location.id == currentLocation?.id && climate?.endDate?.take(4)?.toIntOrNull() == year - 1) return
        appSettings.markReminder(location.id, year)
        AlertDialog.Builder(this)
            .setTitle("Устаревшая климатическая база")
            .setMessage("Для точки «${location.displayName}» ещё не учтены данные за прошлый год.")
            .setPositiveButton("Обновить") { _, _ -> startClimateDownload(location, forceRefresh = true) }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun showNotificationSettings() {
        val settings = notificationSettings
        var hour = settings.hour
        var minute = settings.minute
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
        }
        val enabled = CheckBox(this).apply {
            text = "Включить ежедневные уведомления"
            isChecked = settings.enabled
        }
        form.addView(enabled)
        val timeButton = Button(this).apply {
            text = String.format(Locale("ru"), "Время: %02d:%02d", hour, minute)
            setOnClickListener {
                TimePickerDialog(this@MainActivity, { _, h, m ->
                    hour = h
                    minute = m
                    text = String.format(Locale("ru"), "Время: %02d:%02d", hour, minute)
                }, hour, minute, true).show()
            }
        }
        form.addView(timeButton)
        form.addView(TextView(this).apply {
            text = "Время считается по часовому поясу основной точки. Android может немного задерживать доставку из-за ограничений фоновой работы."
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, dp(8), 0, dp(4))
        })
        val dialog = AlertDialog.Builder(this)
            .setTitle("Ежедневные уведомления")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                settings.hour = hour
                settings.minute = minute
                val shouldEnable = enabled.isChecked
                settings.enabled = shouldEnable
                dialog.dismiss()
                if (!shouldEnable) {
                    DailyNotificationScheduler.cancel(this)
                    Toast.makeText(this, "Уведомления выключены.", Toast.LENGTH_SHORT).show()
                } else if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
                } else {
                    DailyNotificationScheduler.schedule(this)
                    Toast.makeText(this, "Ежедневные уведомления включены.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialog.show()
    }

    private fun manageLocations() {
        val locations = locationStore.all()
        if (locations.isEmpty()) {
            Toast.makeText(this, "Сохранённых точек нет.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Управление точками")
            .setItems(locations.map { it.displayName }.toTypedArray()) { _, which ->
                manageLocation(locations[which])
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun manageLocation(location: SavedLocation) {
        val actions = mutableListOf("Сделать основной", "Переименовать", "Удалить")
        if (location.climateFile != null) actions.add("Перепроверить статистику")
        val stale = isClimateStale(location)
        if (stale) actions.add("Обновить за новый 30-летний период")
        if (location.climateFile == null) actions.add("Загрузить климатическую базу")
        AlertDialog.Builder(this)
            .setTitle(location.displayName)
            .setItems(actions.toTypedArray()) { _, which ->
                when (actions[which]) {
                    "Сделать основной" -> {
                        locationStore.setPrimary(location.id)
                        if (notificationSettings.enabled) DailyNotificationScheduler.schedule(this)
                        Toast.makeText(this, "Основная точка изменена.", Toast.LENGTH_SHORT).show()
                    }
                    "Переименовать" -> renameLocation(location)
                    "Удалить" -> confirmDeleteLocation(location)
                    "Перепроверить статистику" -> {
                        val database = runCatching { dataRepository.loadClimate(location.climateFile!!) }.getOrNull()
                        val start = database?.startDate?.take(4)?.toIntOrNull()
                        val end = database?.endDate?.take(4)?.toIntOrNull()
                        startClimateDownload(location, true, start, end)
                    }
                    "Обновить за новый 30-летний период" -> {
                        startClimateDownload(location, forceRefresh = true, onFinished = { success ->
                            if (success && location.id == currentLocation?.id) {
                                appSettings.currentOnlyUpdateYear = LocalDate.now().year
                            }
                        })
                    }
                    "Загрузить климатическую базу" -> startClimateDownload(location)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun renameLocation(location: SavedLocation) {
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(location.name)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Переименовать точку")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                locationStore.rename(location.id, input.text.toString())
                currentLocation = locationStore.current()
                if (notificationSettings.enabled) DailyNotificationScheduler.schedule(this)
                loadCurrentClimate()
                render()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun confirmDeleteLocation(location: SavedLocation) {
        AlertDialog.Builder(this)
            .setTitle("Удалить точку?")
            .setMessage("Будет удалена точка «${location.displayName}» и её климатическая таблица.")
            .setPositiveButton("Удалить") { _, _ ->
                val removed = locationStore.delete(location.id)
                removed?.climateFile?.takeIf { it.startsWith("climate/") }?.let { File(filesDir, it).delete() }
                removed?.let { File(filesDir, "climate/raw/${it.id}.csv.gz").delete() }
                currentLocation = locationStore.current()
                loadCurrentClimate()
                render()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addSection(text: String) = addSectionTo(stats, text)

    private fun addSectionTo(target: LinearLayout, text: String) {
        target.addView(TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(20), 0, dp(20))
        })
    }

    private fun addValue(title: String, value: String, note: String? = null, target: LinearLayout = stats) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        card.addView(TextView(this).apply {
            text = if (note != null) title + " (" + "учтено лет: " + note.removePrefix("Учтено лет: ") + ")" else title
            textSize = 13f
            setTextColor(Color.rgb(92, 105, 118))
        })
        card.addView(TextView(this).apply {
            text = value
            textSize = 22f
            setTextColor(Color.rgb(25, 48, 70))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, dp(3), 0, 0)
        })
        target.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun temperature(value: Double?): String =
        value?.let { String.format(Locale("ru"), "%.1f °C", it) } ?: "Нет данных"

    private fun extreme(value: Double?, year: Int?): String =
        if (value == null || year == null) "Нет данных"
        else String.format(Locale("ru"), "%.1f °C • %d г.", value, year)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val STATE_DATE = "selected_date"
        private const val REQUEST_LOCATION = 71
        private const val REQUEST_NOTIFICATIONS = 72
    }
}
