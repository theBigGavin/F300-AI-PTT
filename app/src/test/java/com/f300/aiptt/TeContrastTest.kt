package com.f300.aiptt

import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG 2.x relative-luminance contrast checks for the native TE palettes. */
class TeContrastTest {
    private fun luminance(color: Int): Double {
        fun channel(value: Int): Double {
            val c = value / 255.0
            return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val r = channel((color shr 16) and 0xff)
        val g = channel((color shr 8) and 0xff)
        val b = channel(color and 0xff)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(foreground: Int, background: Int): Double {
        val a = luminance(foreground)
        val b = luminance(background)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun require(pair: String, foreground: Int, background: Int, minimum: Double = 4.5) {
        val ratio = contrast(foreground, background)
        assertTrue("%s contrast %.2f < %.1f".format(pair, ratio, minimum), ratio >= minimum)
    }

    @Test
    fun puttySmallTextMeetsAaOnEveryPageStopAndCard() {
        val p = TePalettes.putty
        for ((name, bg) in listOf("pageTop" to p.pageTop, "putty" to TeTokens.PUTTY, "pageBottom" to p.pageBottom, "card" to p.card)) {
            require("putty muted/$name", p.muted, bg)
            require("putty onPageSoft/$name", p.onPageSoft, bg)
        }
        // tealInk is only used for text/icons placed on cards (cream), never directly on page stops.
        require("putty tealInk/card", p.tealInk, p.card)
        require("putty onCard/card", p.onCard, p.card)
        require("putty onCardSoft/card", p.onCardSoft, p.card)
        require("putty orangeInk/card", p.orangeInk, p.card)
        require("putty noticeInk/noticeBg", p.noticeInk, p.noticeBg)
        require("putty draftTitle/bg", p.draftProposalTitle, p.draftProposalBg)
        require("putty draftNote/bg", p.draftProposalNote, p.draftProposalBg)
        require("putty draftText/field", p.draftProposalText, p.draftProposalField)
        // Signal fills carry dark ink, not white text.
        require("putty inkOnSignal/orange", p.inkOnSignal, p.orange)
        require("putty inkOnSignal/orangeHi", p.inkOnSignal, p.orangeHi)
        require("putty inkOnSignal/teal", p.inkOnSignal, p.teal)
        require("putty inkOnSignal/tealHi", p.inkOnSignal, p.tealHi)
        require("putty inkOnSignal/yellow", p.inkOnSignal, p.yellow)
    }

    @Test
    fun graphiteSmallTextMeetsAaOnEverySurface() {
        val p = TePalettes.graphite
        for ((name, bg) in listOf("pageTop" to p.pageTop, "pageBottom" to p.pageBottom, "card" to p.card)) {
            require("graphite muted/$name", p.muted, bg)
            require("graphite onPageSoft/$name", p.onPageSoft, bg)
            require("graphite tealInk/$name", p.tealInk, bg)
        }
        for ((name, bg) in listOf("pageTop" to p.pageTop, "pageBottom" to p.pageBottom)) {
            require("graphite onPage/$name", p.onPage, bg)
        }
        require("graphite onDock/dock", p.onDock, p.dock)
        require("graphite onDockSoft/dock", p.onDockSoft, p.dock)
        require("graphite onCard/card", p.onCard, p.card)
        require("graphite onCardSoft/card", p.onCardSoft, p.card)
        require("graphite orangeInk/card", p.orangeInk, p.card)
        require("graphite noticeInk/noticeBg", p.noticeInk, p.noticeBg)
        require("graphite draftTitle/bg", p.draftProposalTitle, p.draftProposalBg)
        require("graphite draftNote/bg", p.draftProposalNote, p.draftProposalBg)
        require("graphite draftText/field", p.draftProposalText, p.draftProposalField)
        require("graphite inkOnSignal/orange", p.inkOnSignal, p.orange)
        require("graphite inkOnSignal/orangeHi", p.inkOnSignal, p.orangeHi)
        require("graphite inkOnSignal/teal", p.inkOnSignal, p.teal)
        require("graphite inkOnSignal/yellow", p.inkOnSignal, p.yellow)
    }

    @Test
    fun recordingOverlayGraphitePaletteMeetsAaOnItsDarkGradient() {
        // TeRecordingOverlay always paints the dark instrument gradient and therefore uses the
        // graphite palette in both themes (using putty's dark text/muted on it was unreadable).
        val p = TePalettes.graphite
        for ((name, bg) in listOf("overlayTop" to 0xFF1D211C.toInt(), "overlayBottom" to 0xFF101310.toInt())) {
            require("overlay muted/$name", p.muted, bg)
            require("overlay onDockSoft/$name", p.onDockSoft, bg)
            require("overlay onDock/$name", p.onDock, bg)
            require("overlay teal/$name", p.teal, bg)
            require("overlay orangeHi/$name", p.orangeHi, bg)
            require("overlay danger/$name", p.danger, bg)
        }
        require("overlay onCard/card", p.onCard, p.card)
        require("overlay onCardSoft/card", p.onCardSoft, p.card)
        require("overlay inkOnSignal/orangeHi", p.inkOnSignal, p.orangeHi)
        require("overlay inkOnSignal/teal", p.inkOnSignal, p.teal)
        require("overlay inkOnSignal/tealHi", p.inkOnSignal, p.tealHi)
        require("overlay inkOnSignal/yellow", p.inkOnSignal, p.yellow)
    }

    @Test
    fun selectedFontChipsUseOnDockInkOnTheDarkDockSurface() {
        // Settings renders the selected font-size chip with dockStroke as its background. It must
        // use the cream onDock ink, not the dark inkOnSignal used on bright orange/teal signals.
        for ((label, p) in listOf("putty" to TePalettes.putty, "graphite" to TePalettes.graphite)) {
            require("$label selected font chip onDock/dockStroke", p.onDock, p.dockStroke)
            require("$label selected font chip onDock/dock", p.onDock, p.dock)
        }
    }

    @Test
    fun keyGuideVolumeSymbolsUseOnCardInkOnCardKeycaps() {
        // TeKeyMapView draws the ＋/－ volume keycaps with palette.card as background. Legacy
        // inkOnSignal on GRAPHITE.card was ~1.17:1; onCard is cream on graphite card and dark ink on
        // putty card.
        for ((label, p) in listOf("putty" to TePalettes.putty, "graphite" to TePalettes.graphite)) {
            require("$label volume key onCard/card", p.onCard, p.card)
        }
    }

    @Test
    fun scanPendingStatusUsesOrangeInkOnCard() {
        // TeScanActivity shows "● FRP-STCP · 待确认" (10.5sp bold) on palette.card. Legacy
        // orangeLo was 2.51:1 on GRAPHITE.card; orangeInk is bright on graphite (5.55:1) and dark
        // orange on PUTTY cream (5.22:1).
        for ((label, p) in listOf("putty" to TePalettes.putty, "graphite" to TePalettes.graphite)) {
            require("$label scan pending orangeInk/card", p.orangeInk, p.card)
        }
    }

    @Test
    fun scanBindTimeoutDangerUsesDangerOnCard() {
        // After the health wait times out, TeScanActivity shows "● 已绑定 · 隧道尚未就绪" with
        // palette.danger on palette.card.
        for ((label, p) in listOf("putty" to TePalettes.putty, "graphite" to TePalettes.graphite)) {
            require("$label scan bind timeout danger/card", p.danger, p.card)
        }
    }
}
