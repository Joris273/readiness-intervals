package com.readiness.app.domain

import java.time.LocalDate

/**
 * Setzt die Domänenschritte zusammen. Reine Funktion: keine Netzzugriffe, kein
 * Speicherzugriff, keine Konfigurationsquelle — alles kommt als Argument herein.
 *
 * Damit ist die gesamte wissenschaftliche Logik ohne Android-Umgebung testbar.
 */
object ReadinessEngine {

    fun evaluate(
        wellness: List<WellnessDay>,
        sessions: List<Session>,
        thresholds: Thresholds,
        cfg: AnalysisConfig,
        today: LocalDate = LocalDate.now(),
        torqueScan: TorqueScan? = null,
        planned: List<PlannedWorkout> = emptyList(),
    ): ReadinessResult {
        val p = cfg.params
        val metrics = MetricsBuilder.build(wellness, sessions, cfg, today)
        val dayLoads = DayLoads.byDate(wellness, sessions, today)
        /* CTL zum Ende des VORTAGS als Maßstab für „Trainingstag" und „großer Tag": die heutige
           Zeile steigt mit der heutigen Einheit, und die Morgenlage hinge sonst davon ab, ob
           schon trainiert wurde. */
        val load = LoadHistoryAnalyzer.analyze(
            sessions, metrics.formCtl ?: metrics.ctl, metrics.hrvRecoveryAlarm && !metrics.confounded, today, p,
            metrics.tsbPct, dayLoads)
        val base = ScoreEngine.buildScore(metrics, p)
        val limits = ScoreEngine.limitingFactors(base.components, metrics, p)
        val score = base.total?.let { maxOf(0, it - load.deduction) }
        var reco = ScoreEngine.buildRecommendation(score, metrics, load, limits, base.components, base.total, p)
        val prog = ProgressionAnalyzer.analyze(wellness, sessions, cfg, today, torqueScan)
        val chart = buildChart(wellness, dayLoads, today)

        val todayIso = today.toString()
        /* Mehrere Einheiten an einem Tag: maßgeblich ist die anspruchsvollste noch offene, sonst die erste. */
        val todays = planned.filter { it.date == todayIso }
        val planToday = todays.filter { !it.done }.maxByOrNull { it.load } ?: todays.firstOrNull()
        val ctlRef = metrics.formCtl ?: metrics.ctl
        val plan = PlanAdvisor.advise(planToday, reco, load, ctlRef, p)

        /* TESTHINWEIS. Ohne Maximaltest misst die eFTP nur, was der Plan verlangt hat. Liegt der
           letzte Test lange zurück und ist heute ein grüner Tag, schlägt die App einen vor — bevorzugt
           anstelle einer geplanten Qualitätseinheit, nie anstelle eines lockeren Tages. */
        val sinceTest = prog.daysSinceTest ?: prog.historyDays?.takeIf { it >= p.effort.testDueDays }
        val testFits = plan == null || (plan.quality && plan.fit != PlanFit.DONE)
        if (reco.morning == Verdict.GREEN && !load.trainedToday && testFits &&
            sinceTest != null && sinceTest >= p.effort.testDueDays)
            reco = reco.copy(notes = reco.notes + Note(NoteCode.TEST_DUE))

        return ReadinessResult(
            score = score, baseScore = base.total, deduction = load.deduction,
            metrics = metrics, components = base.components, limitingFactors = limits,
            loadHistory = load, recommendation = reco, thresholds = thresholds, progression = prog,
            chart = chart, plan = plan,
            subjectiveTrend = SubjectiveTrends.analyze(wellness, today, metrics.tsbPct, p),
            planTomorrow = planned.filter { it.date == today.plusDays(1).toString() }.maxByOrNull { it.load },
        )
    }

    /** Tagesreihe der letzten 30 Tage für die Verlaufsdiagramme. */
    private fun buildChart(wellness: List<WellnessDay>, loadByDay: Map<String, Double>, today: LocalDate): List<ChartPoint> {
        val byDate = wellness.associateBy { it.date }
        return (29 downTo 0).map { back ->
            val d = today.minusDays(back.toLong()).toString()
            val w = byDate[d]
            // Form wie überall in der App: Stand zum Ende des Vortags, also mit dem man in den Tag geht
            val prev = byDate[today.minusDays(back + 1L).toString()]
            val load = loadByDay[d] ?: 0.0
            /* Heute: CTL/ATL der Wellness-Zeile enthalten die GEPLANTE Einheit (Prognose von
               intervals.icu). Deshalb aus dem Vortag und der tatsächlichen Last von heute fortschreiben —
               dieselbe Rechnung, die intervals.icu nach dem Hochladen anstellt. */
            val (ctl, atl) = if (back == 0 && prev?.ctl != null && prev.atl != null)
                (prev.ctl + (load - prev.ctl) / 42.0) to (prev.atl + (load - prev.atl) / 7.0)
            else w?.ctl to w?.atl
            ChartPoint(
                date = d, ctl = ctl, atl = atl,
                tsb = if (prev?.ctl != null && prev.atl != null) prev.ctl - prev.atl else null,
                hrv = w?.hrv, load = load,
            )
        }
    }
}
