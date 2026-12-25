package com.himalayandash.app.aa

import android.os.SystemClock
import com.andrerinas.headunitrevived.aap.protocol.proto.Input
import com.himalayandash.app.dash.DashButtonEvent

/**
 * Translates Himalayan 450 handlebar joystick button codes into Android Auto rotary scroll and key events.
 *
 * Map mode (default):
 *   Left (0x14) / Right (0x13) -> Rotary Scroll (-1 / +1) to highlight UI & Pan/Zoom buttons
 *   Down (0x15)                -> Enter/Click highlighted item
 *
 * 4-Way / Media mode (after pressing Center 0x18 on the handlebar):
 *   In MAP_PAN mode: Left/Right/Up/Down -> D-Pad arrows (pans Google Maps in Pan mode & navigates menus), Center (0x05) -> Enter
 *   In MEDIA mode:   Left/Right/Center -> Prev/Next/PlayPause, Up/Down -> Scroll (-1/+1)
 */
object JoystickInputMapper {
    enum class Mode(val label: String) {
        MAP_PAN("Focus & 4-Way Pan"),
        MEDIA("Focus & Media Keys"),
    }

    sealed interface AaAction {
        data class Key(val keycode: Int) : AaAction
        data class Scroll(val delta: Int) : AaAction
    }

    const val KEY_SCROLL_WHEEL = 65536
    const val KEY_UP = 19
    const val KEY_DOWN = 20
    const val KEY_LEFT = 21
    const val KEY_RIGHT = 22
    const val KEY_ENTER = 23
    const val KEY_BACK = 4
    const val KEY_HOME = 3
    const val KEY_ASSISTANT = 84
    const val KEY_CALL = 5
    const val KEY_ENDCALL = 6
    const val KEY_MEDIA_PLAY_PAUSE = 85
    const val KEY_MEDIA_NEXT = 87
    const val KEY_MEDIA_PREVIOUS = 88
    const val KEY_MEDIA = 65537
    const val KEY_NAVIGATION = 65538
    const val KEY_TEL = 65540

    val SUPPORTED_KEYCODES = listOf(
        KEY_SCROLL_WHEEL, KEY_UP, KEY_DOWN, KEY_LEFT, KEY_RIGHT, KEY_ENTER,
        KEY_BACK, KEY_HOME, KEY_ASSISTANT, KEY_MEDIA_NEXT, KEY_MEDIA_PREVIOUS,
        KEY_MEDIA_PLAY_PAUSE, KEY_CALL, KEY_ENDCALL, KEY_NAVIGATION, KEY_MEDIA, KEY_TEL,
    )

    fun map(event: DashButtonEvent, mode: Mode): AaAction? = when (event) {
        // Map mode on the dash
        is DashButtonEvent.ZoomIn -> AaAction.Scroll(-1)   // 0x14 (Left)
        is DashButtonEvent.ZoomOut -> AaAction.Scroll(1)   // 0x13 (Right)
        is DashButtonEvent.MapDown -> AaAction.Key(KEY_ENTER) // 0x15 (Down) -> Click/Select
        is DashButtonEvent.JoystickIn -> null              // 0x18 switches dash into Media mode
        is DashButtonEvent.JoystickBack -> AaAction.Key(KEY_BACK)

        // Media mode on the dash (entered via Center press 0x18)
        is DashButtonEvent.PrevTrack -> when (mode) {      // 0x0A (Left)
            Mode.MAP_PAN -> AaAction.Key(KEY_LEFT)
            Mode.MEDIA -> AaAction.Key(KEY_MEDIA_PREVIOUS)
        }
        is DashButtonEvent.NextTrack -> when (mode) {      // 0x09 (Right)
            Mode.MAP_PAN -> AaAction.Key(KEY_RIGHT)
            Mode.MEDIA -> AaAction.Key(KEY_MEDIA_NEXT)
        }
        is DashButtonEvent.VolumeUp -> when (mode) {       // 0x06 (Up)
            Mode.MAP_PAN -> AaAction.Key(KEY_UP)
            Mode.MEDIA -> AaAction.Scroll(-1)
        }
        is DashButtonEvent.VolumeDown -> when (mode) {     // 0x07 (Down)
            Mode.MAP_PAN -> AaAction.Key(KEY_DOWN)
            Mode.MEDIA -> AaAction.Scroll(1)
        }
        is DashButtonEvent.PlayPause -> when (mode) {      // 0x05 (Center)
            Mode.MAP_PAN -> AaAction.Key(KEY_ENTER)
            Mode.MEDIA -> AaAction.Key(KEY_MEDIA_PLAY_PAUSE)
        }
        is DashButtonEvent.Unknown -> null
    }

    fun buildKeyReport(keycode: Int, down: Boolean): Input.InputReport =
        Input.InputReport.newBuilder()
            .setTimestamp(SystemClock.elapsedRealtimeNanos() / 1000L)
            .setKeyEvent(
                Input.KeyEvent.newBuilder()
                    .addKeys(
                        Input.Key.newBuilder()
                            .setKeycode(keycode)
                            .setDown(down)
                            .setMetastate(0)
                            .setLongpress(false)
                            .build()
                    )
                    .build()
            )
            .build()

    fun buildRotaryReport(delta: Int): Input.InputReport =
        Input.InputReport.newBuilder()
            .setTimestamp(SystemClock.elapsedRealtimeNanos() / 1000L)
            .setRelativeEvent(
                Input.RelativeEvent.newBuilder()
                    .addData(
                        Input.RelativeEvent_Rel.newBuilder()
                            .setKeycode(KEY_SCROLL_WHEEL)
                            .setDelta(delta)
                            .build()
                    )
                    .build()
            )
            .build()
}
