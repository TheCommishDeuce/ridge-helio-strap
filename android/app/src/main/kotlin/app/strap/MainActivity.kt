package app.strap

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import app.strap.ui.settings.LocalUnits
import app.strap.ui.shell.Shell
import app.strap.ui.theme.MetricTone
import app.strap.ui.theme.MetricColors
import app.strap.ui.components.tinted
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.strap.api.Reader
import app.strap.sync.SyncService
import app.strap.sync.SyncState
import app.strap.ui.DiagnosticsScreen
import app.strap.ui.Loading
import app.strap.ui.activity.ActivityScreen
import app.strap.ui.components.InfoSheet
import app.strap.ui.components.LocalInfo
import app.strap.ui.components.LocalSnackbar
import app.strap.ui.detail.DetailMetric
import app.strap.ui.detail.MetricDetailScreen
import app.strap.ui.isRunning
import app.strap.ui.activity.StrainScreen
import app.strap.ui.activity.TrainingCalendarSheet
import app.strap.ui.activity.SessionActions
import app.strap.ui.activity.WorkoutScreen
import app.strap.ui.activity.GymSessionScreen
import app.strap.ui.activity.TrackScreen
import app.strap.ui.biology.BiologyScreen
import app.strap.ui.components.CalendarSheet
import app.strap.ui.journal.JournalLogger
import app.strap.ui.journal.JournalScreen
import app.strap.ui.settings.BackgroundScreen
import app.strap.ui.settings.ProfileScreen
import app.strap.ui.settings.SettingsScreen
import app.strap.ui.setup.ServerStep
import app.strap.ui.setup.OpenGymStep
import app.strap.ui.setup.DawarichStep
import app.strap.ui.setup.HealthConnectStep
import app.strap.ui.setup.SetupFlow
import app.strap.ui.setup.StrapStep
import app.strap.ui.shell.BottomBar
import app.strap.ui.shell.FullScreen
import app.strap.ui.shell.LiveSteps
import app.strap.ui.shell.Pushed
import app.strap.ui.shell.Refreshable
import app.strap.ui.shell.SyncOnOpen
import app.strap.ui.shell.SyncSnackbar
import app.strap.ui.shell.Tab
import app.strap.ui.shell.TopBar
import app.strap.ui.shell.rememberShell
import app.strap.ui.shell.rememberToday
import app.strap.ui.sleep.SleepScreen
import app.strap.ui.strap.StrapScreen
import app.strap.ui.theme.LocalMetricColors
import app.strap.ui.theme.NightTheme
import app.strap.ui.theme.StrapTheme
import app.strap.ui.today.RecoveryContent
import app.strap.ui.today.TimelineScreen
import app.strap.ui.today.TodayContent
import app.strap.ui.today.WeatherBackdrop
import app.strap.ui.shell.DaySwipe
import app.strap.ui.shell.Shortcut
import app.strap.ui.settings.LocalShown
import app.strap.ui.settings.TodayCard
import app.strap.ui.settings.SourcesScreen
import app.strap.ui.settings.WeatherScreen
import app.strap.ui.today.TodayNav
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** The tab a widget asked for (D39), taken once by the shell. */
    private val requestedTab = mutableStateOf<Tab?>(null)

    /** The workout a "Workout detected" notification opens (its start, epoch ms). */
    private val requestedWorkout = mutableStateOf<Long?>(null)

    /** A launcher shortcut's action, waiting for the shell. */
    private val requestedShortcut = mutableStateOf<Shortcut?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as StrapApp
        take(intent)
        setContent { StrapTheme { AppShell(app, requestedTab, requestedWorkout, requestedShortcut) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent?) {
        requestedTab.value = tabOf(intent)
        requestedWorkout.value = intent?.getLongExtra(EXTRA_WORKOUT, -1L)?.takeIf { it >= 0 }
        requestedShortcut.value = Shortcut.of(intent)
    }

    companion object {
        const val EXTRA_TAB: String = "tab"
        const val EXTRA_WORKOUT: String = "workout"

        private fun tabOf(intent: Intent?): Tab? = intent?.getStringExtra(EXTRA_TAB)?.let { name -> Tab.entries.firstOrNull { it.name == name } }
    }
}

@Composable
private fun AppShell(app: StrapApp, requestedTab: MutableState<Tab?>, requestedWorkout: MutableState<Long?>, requestedShortcut: MutableState<Shortcut?>) {
    // First run (D27, D34): until the strap is paired and a server is set (or declined), only setup shows.
    var setUp by remember { mutableStateOf(app.vault.load() != null && (app.vault.loadServer() != null || app.withoutServer)) }
    if (!setUp) {
        FullScreen { SetupFlow(app) { setUp = true } }
        return
    }
    val shell = rememberShell()
    LaunchedEffect(requestedTab.value) { requestedTab.value?.let { shell.select(it); requestedTab.value = null } }
    LaunchedEffect(requestedWorkout.value) {
        requestedWorkout.value?.let {
            shell.select(Tab.ACTIVITY)
            // Back from the workout lands on its day, not today.
            shell.fitnessDay = java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            shell.push(Pushed.Workout(it))
            requestedWorkout.value = null
        }
    }
    val sync by app.syncRunner.state.collectAsStateWithLifecycle()
    val lastSync = remember(sync) { app.store.lastSync()?.first }
    // The phone works every number out itself (D34).
    val api: Reader = remember { app.reader() }
    val version by app.science.version.collectAsState()
    val gymChanges by app.openGym.changes.collectAsState()
    val colors = LocalMetricColors.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showSnack: (String, String?, (() -> Unit)?) -> Unit = { text, action, onAction ->
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(text, action, duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }
    val top = shell.top
    // Back from another tab returns to Today; only back on Today leaves the app (issue #3).
    BackHandler(enabled = top == null && shell.tab != Tab.TODAY) { shell.select(Tab.TODAY) }
    BackHandler(enabled = top != null) { shell.pop() }
    SyncSnackbar(app, sync, showSnack)
    SyncOnOpen(app)
    LiveSteps(app, shell)
    val live by app.syncRunner.live.collectAsState()
    val today by rememberToday(api, shell.day, sync, version + shell.journalEdits,
        needed = shell.tab == Tab.TODAY || top == Pushed.Timeline || top == Pushed.Recovery)

    when (top) {
        Pushed.ChangeStrap -> return FullScreen { StrapStep(app, onCancel = shell::pop) { shell.pop() } }
        Pushed.ChangeServer -> return FullScreen { ServerStep(app, onCancel = shell::pop) { app.background.scheduleBackup(true); shell.pop() } }
        Pushed.OpenGymSetup -> return FullScreen { OpenGymStep(app) { shell.pop() } }
        Pushed.DawarichSetup -> return FullScreen { DawarichStep(app) { shell.pop() } }
        Pushed.HealthConnectSetup -> return FullScreen { HealthConnectStep(app) { shell.pop() } }
        else -> {}
    }

    val nav = TodayNav(
        recovery = { shell.push(Pushed.Recovery) },
        sleep = { shell.select(Tab.SLEEP) },
        activity = { shell.select(Tab.ACTIVITY) },
        journal = { shell.push(Pushed.Journal) },
        heart = { shell.push(Pushed.Detail(DetailMetric.hr(colors))) },
        stress = { shell.push(Pushed.Detail(DetailMetric.stress(colors))) },
        steps = { shell.push(Pushed.Detail(DetailMetric.steps(colors))) },
        timeline = { shell.push(Pushed.Timeline) },
        strain = { shell.push(Pushed.Strain) },
        selectDay = { shell.day = it },
    )
    val shown = today.data?.takeIf { it.day == shell.day }
    // Journal entries made outside the journal: write, reload the day, say so; a weight re-derives.
    val logger = JournalLogger(
        add = { kind, amount, name, at, done ->
            scope.launch {
                app.owner.add(kind, amount, name, at)
                shell.journalEdits++
                showSnack(done, null, null)
                if (kind == "weight") app.science.update(at)
            }
        },
        setStatus = { day, status ->
            scope.launch {
                app.owner.setStatus(day, status)
                shell.journalEdits++
                showSnack(day.format(java.time.format.DateTimeFormatter.ofPattern("d MMM")) + " marked " + status.label.lowercase(), null, null)
            }
        },
    )

    // The owner's changes to the workout list (D43): written on the phone, then the days re-derive.
    val sessions = remember(app) {
        fun changed(at: java.time.Instant?, done: String) = scope.launch {
            showSnack(done, null, null)
            at?.let { app.science.update(it) }
        }
        SessionActions(
            add = { sport, from, to -> changed(app.owner.addSession(sport, from, to), "Session added") },
            edit = { w, sport, from, to -> changed(app.owner.editWorkout(w, sport, from, to), "Workout changed") },
            hide = { w -> changed(app.owner.hideWorkout(w), if (w.origin == strap.science.Workout.Origin.ADDED) "Session deleted" else "Workout hidden") },
            undo = { id -> changed(app.owner.undoSession(id), "Shown as the strap recorded it") },
            hidden = { day ->
                val zone = java.time.ZoneId.systemDefault()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.owner.sessions(day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant())
                        .filter { it.action == strap.science.SessionOverlay.Action.HIDE && it.start.atZone(zone).toLocalDate() == day }
                }
            },
            walks = { day ->
                val zone = java.time.ZoneId.systemDefault()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    app.owner.shortWalks(day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant())
                }
            },
            // An edit to its own sport and window: the owner says it was a workout, and the strap's figures stay.
            keep = { w -> changed(app.owner.editWorkout(w, w.sport, w.start, w.end), "Kept as a workout") },
            heartRate = { from, to -> api.heartRate(from, to) },
            possible = { day -> app.science.possibleWorkouts(day) },
        )
    }

    // A launcher shortcut: do what it names, on the screen it belongs to.
    LaunchedEffect(requestedShortcut.value) {
        val s = requestedShortcut.value ?: return@LaunchedEffect
        requestedShortcut.value = null
        when (s) {
            Shortcut.COFFEE -> {
                shell.select(Tab.TODAY)
                shell.day = java.time.LocalDate.now()
                logger.add("caffeine", 95.0, "coffee", java.time.Instant.now(), "Coffee logged")
            }
            Shortcut.SESSION -> {
                shell.select(Tab.ACTIVITY)
                shell.fitnessDay = java.time.LocalDate.now()
                shell.addSession = true
            }
            Shortcut.SYNC -> {
                shell.select(Tab.TODAY)
                SyncService.start(app)
            }
            Shortcut.FIND -> {
                shell.select(Tab.STRAP)
                scope.launch { app.syncRunner.findStrap()?.let { showSnack(it, null, null) } }
            }
        }
    }

    val shownCards by app.visibility.shown.collectAsState()
    val units by app.unitChoice.units.collectAsState()
    // Today's weather (D52): fetched while Today is up, at most every 30 minutes.
    val weatherOn by app.weather.settingsFlow.collectAsState()
    val weatherNow by app.weather.now.collectAsState()
    LaunchedEffect(shell.tab, weatherOn, sync) { if (shell.tab == Tab.TODAY && weatherOn.on) app.weather.refresh() }
    val weatherShown = weatherNow.takeIf { weatherOn.on && shownCards.card(TodayCard.WEATHER) }
    CompositionLocalProvider(LocalInfo provides { shell.sheet = it }, LocalSnackbar provides showSnack, LocalShown provides shownCards, LocalUnits provides units) {
        NightTheme(enabled = top == null && shell.tab == Tab.SLEEP) {
            // Each screen's tone fades in from the very top, behind the status and top bars (Bevel's screens).
            val tone = screenTone(shell, colors)
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).let { if (tone != null) it.tinted(tone) else it })
            if (top == null && shell.tab == Tab.TODAY && shell.day == java.time.LocalDate.now()) weatherShown?.let { WeatherBackdrop(it.kind) }
            Scaffold(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                snackbarHost = {
                    // Above the extended FAB on the tabs that have one.
                    val fab = top == null && shell.tab == Tab.STRAP
                    SnackbarHost(snackbar, Modifier.padding(bottom = if (fab) 80.dp else 0.dp)) { data ->
                        Snackbar(data, shape = RoundedCornerShape(8.dp), modifier = Modifier.padding(horizontal = 16.dp),
                            actionColor = MaterialTheme.colorScheme.inversePrimary)
                    }
                },
                topBar = { TopBar(shell, sync, lastSync) { SyncService.start(app) } },
                bottomBar = { BottomBar(shell) },
            ) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    when {
                        top == Pushed.Settings -> SettingsScreen(
                            app,
                            onChangeStrap = { shell.push(Pushed.ChangeStrap) },
                            onChangeServer = { shell.push(Pushed.ChangeServer) },
                            onDiagnostics = { shell.push(Pushed.Diagnostics) },
                            onBackground = { shell.push(Pushed.Background) },
                            onProfile = { shell.push(Pushed.Profile) },
                            onOpenGym = { shell.push(Pushed.OpenGymSetup) },
                            onDawarich = { shell.push(Pushed.DawarichSetup) },
                            onHealthConnect = { shell.push(Pushed.HealthConnectSetup) },
                            onSources = { shell.push(Pushed.Sources) },
                            onWeather = { shell.push(Pushed.Weather) },
                        )
                        top == Pushed.Sources -> SourcesScreen(app) { shell.push(Pushed.Weather) }
                        top == Pushed.Weather -> WeatherScreen(app)
                        top == Pushed.Profile -> ProfileScreen(app.owner) { scope.launch { app.science.update(null) } }
                        top == Pushed.Diagnostics -> DiagnosticsScreen(app)
                        top == Pushed.Background -> BackgroundScreen(app)
                        top is Pushed.Detail -> MetricDetailScreen(api, top.metric, shell.day)
                        top == Pushed.Strain -> StrainScreen(api, shell.day, onGym = { g -> shell.push(Pushed.GymSession(g.id)) },
                            onTrack = { id -> shell.push(Pushed.Track(shell.day.toEpochDay(), id)) }) { w -> shell.push(Pushed.Workout(w.start.toEpochMilli())) }
                        top is Pushed.Workout -> WorkoutScreen(api, java.time.Instant.ofEpochMilli(top.startMs), sessions,
                            onGym = { g -> shell.push(Pushed.GymSession(g.id)) },
                            onTrack = { id -> shell.push(Pushed.Track(java.time.Instant.ofEpochMilli(top.startMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay(), id)) },
                        ) { shell.pop() }
                        top is Pushed.GymSession -> GymSessionScreen(api, app.exerciseNames, top.id) { w -> shell.push(Pushed.Workout(w.start.toEpochMilli())) }
                        top is Pushed.Track -> TrackScreen(api, java.time.LocalDate.ofEpochDay(top.day), top.id, onWorkout = { w -> shell.push(Pushed.Workout(w.start.toEpochMilli())) }) { id ->
                            shell.push(Pushed.Track(top.day, id))
                        }
                        top == Pushed.Journal -> JournalScreen(api, app.owner) { at -> app.science.update(at) }
                        top == Pushed.Timeline -> shown?.let { TimelineScreen(it, nav, logger) } ?: Loading(today.error)
                        top == Pushed.Recovery -> shown?.let {
                            RecoveryContent(api, it, { d -> shell.day = d }, onTrend = { shell.push(Pushed.Detail(DetailMetric.recovery(colors))) }) {
                                shell.push(Pushed.Detail(DetailMetric.sdnn(colors)))
                            }
                        } ?: Loading(today.error)
                        else -> Refreshable(sync.isRunning, onRefresh = { SyncService.start(app) }) {
                            when (shell.tab) {
                                Tab.TODAY -> DaySwipe(shell.day, { shell.day = it }) { shown?.let { TodayContent(it, nav, logger, liveSteps = live?.steps, weather = weatherShown) } ?: Loading(today.error) }
                                Tab.SLEEP -> DaySwipe(shell.day, { shell.day = it }) { SleepScreen(api, shell.day, { shell.day = it }, (sync is SyncState.Finished) to version) }
                                Tab.ACTIVITY -> DaySwipe(shell.fitnessDay, { shell.fitnessDay = it }) { ActivityScreen(api, Triple(sync is SyncState.Finished, version, gymChanges), onWorkout = { w -> shell.push(Pushed.Workout(w.start.toEpochMilli())) },
                                    onGym = { g -> shell.push(Pushed.GymSession(g.id)) }, onTrack = { day, id -> shell.push(Pushed.Track(day.toEpochDay(), id)) },
                                    day = shell.fitnessDay, onDay = { shell.fitnessDay = it }, actions = sessions,
                                    addNow = shell.addSession, onAddOpened = { shell.addSession = false }) }
                                Tab.BIOLOGY -> BiologyScreen(api, app.owner, Triple(sync is SyncState.Finished, version, gymChanges), onSleep = { shell.select(Tab.SLEEP) },
                                    onGym = { g -> shell.push(Pushed.GymSession(g.id)) }) { w -> shell.push(Pushed.Workout(w.start.toEpochMilli())) }
                                Tab.STRAP -> StrapScreen(app, sync)
                            }
                        }
                    }
                }
            }
        }
    }
    shell.sheet?.let { InfoSheet(it) { shell.sheet = null } }
    if (shell.trainingCalendar) TrainingCalendarSheet(api, onDismiss = { shell.trainingCalendar = false },
        onDay = { d -> shell.trainingCalendar = false; shell.stack.clear(); shell.fitnessDay = d },
        onGym = { g -> shell.trainingCalendar = false; shell.push(Pushed.GymSession(g.id)) }) { w ->
        shell.trainingCalendar = false
        shell.push(Pushed.Workout(w.start.toEpochMilli()))
    }
    shell.calendar?.let { metric -> CalendarSheet(api, shell.day, metric, onDismiss = { shell.calendar = null }) { shell.day = it; shell.calendar = null } }
}

/** The tone a screen's top fades from: its metric's, or none (the Sleep tab has the night palette). */
private fun screenTone(shell: Shell, colors: MetricColors): MetricTone? = when (val top = shell.top) {
    Pushed.Recovery -> colors.recoveryTone
    Pushed.Strain, is Pushed.Workout, is Pushed.GymSession -> colors.strainTone
    is Pushed.Track -> colors.stepsTone
    is Pushed.Detail -> top.metric.tone
    Pushed.Journal -> colors.energyTone
    Pushed.Timeline -> colors.neutralTone
    null -> when (shell.tab) {
        Tab.TODAY -> colors.recoveryTone
        Tab.SLEEP -> null
        Tab.ACTIVITY -> colors.strainTone
        Tab.BIOLOGY -> colors.recoveryTone
        Tab.STRAP -> colors.neutralTone
    }
    else -> null
}
