package io.github.wifidating.huelle

import android.app.Application

/** Hält den Funk am Leben, auch wenn das Fenster zu ist (der Hintergrunddienst hält den Prozess). */
class HuelleApp : Application() {
    val funk: Funk by lazy { Funk(this) }
    val flyer: Flyer by lazy { Flyer(this) }
}
