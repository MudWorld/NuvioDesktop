package com.nuvio.app.features.updater

/**
 * The text of the "Was ist neu" window on the PC.
 *
 * Before every new PC version: add a block at the TOP with the next higher id, in simple German, without
 * technical words. Never change or remove the id of an older block. Without a new block no window opens.
 */
internal object WhatsNewNotes {
    val all: List<PatchNotes> = listOf(
        PatchNotes(
            id = 3,
            added = listOf(
                "Das Rechtsklick-Menü für Freunde gibt es jetzt auch im Player, dazu die Seite „Gemeinsam“.",
                "Abstimmungen gehen jetzt auch im Player: Der Gastgeber wählt die Titel aus, alle am PC stimmen direkt dort ab.",
                "Downloads sind schneller: Eine langsame Leitung bremst nicht mehr den ganzen Download.",
                "Es laden jetzt bis zu zwei Downloads gleichzeitig.",
                "Der Knopf „Intro überspringen“ ist flacher und sieht jetzt aus wie am Fernseher.",
            ),
            fixed = listOf(
                "Erlaubt eine Quelle nur wenige Verbindungen, bricht der Download nicht mehr ab.",
                "Nach einer Pause geht ein Download dort weiter, wo er aufgehört hat.",
                "Downloads von VOE haben jetzt auch Ton. Bisher wurde dort nur das Bild geladen.",
                "In der Download-Liste verdeckt der Freunde-Knopf nicht mehr den Löschen-Knopf.",
            ),
        ),
        PatchNotes(
            id = 2,
            added = listOf(
                "Rechtsklick auf einen Freund öffnet ein Menü: zur Watch Party einladen, mitgucken, Nachricht schreiben, stummschalten und mehr.",
            ),
            fixed = listOf(
                "Bei einer Abstimmung mit vielen Titeln sind im kleinen Freunde-Fenster die Knöpfe und der Chat wieder erreichbar.",
            ),
        ),
        PatchNotes(
            id = 1,
            added = listOf(
                "Watch Party wie eine Lobby: Startet der Gastgeber etwas anderes, kommen alle am PC automatisch mit.",
                "Neuer Warteraum mit Raumcode und Chat, noch bevor ein Film läuft. Der Gastgeber kann abstimmen lassen, was ihr guckt.",
                "Freunde und Watch Party liegen zusammen in einem Menü, auch im Player, dort mit Chat.",
                "Große Filmbilder in Freundesliste und Watch Party. Schlicht geht auch: in den Freunde-Einstellungen „Minimalistisch“ wählen.",
                "Dieses Fenster nach jedem Update.",
            ),
            fixed = listOf(
                "Videos starten jetzt mit etwas Vorrat und bleiben kurz nach dem Start nicht mehr so leicht hängen.",
                "Der Zurück-Knopf funktioniert wieder, wenn du eine Empfehlung mehrmals angeklickt hast.",
            ),
        ),
    )
}
