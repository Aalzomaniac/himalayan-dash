package com.himalayandash.app.aa

import com.andrerinas.headunitrevived.aap.protocol.proto.Input
import com.himalayandash.app.dash.DashButtonEvent

/**
 * Translates Himalayan 450 handlebar joystick button codes into Android Auto key events.
 */
object JoystickInputMapper {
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

    fun toAndroidAutoKey(event: DashButtonEvent): Int? = when (event) {
        is DashButtonEvent.ZoomIn -> KEY_RIGHT
        is DashButtonEvent.ZoomOut -> KEY_LEFT
        is DashButtonEvent.JoystickIn -> KEY_ENTER
        is DashButtonEvent.JoystickBack -> KEY_BACK
        is DashButtonEvent.NextTrack -> KEY_MEDIA_NEXT
        is DashButtonEvent.PrevTrack -> KEY_MEDIA_PREVIOUS
        is DashButtonEvent.PlayPause -> KEY_MEDIA_PLAY_PAUSE
        is DashButtonEvent.VolumeUp -> KEY_UP
        is DashButtonEvent.VolumeDown -> KEY_DOWN
        is DashButtonEvent.Unknown -> null
    }

    fun buildKeyReport(keycode: Int, down: Boolean): Input.InputReport =
        Input.InputReport.newBuilder()
            .setTimestamp(System.nanoTime() / 1000L)
            .setKeyEvent(
                Input.KeyEvent.newBuilder()
                    .addKeys(
                        Input.Key.newBuilder()
                            .setKeycode(keycode)
                            .setDown(down)
                            .build()
                    )
                    .build()
            )
            .build()

    fun buildRotaryReport(delta: Int): Input.InputReport =
        Input.InputReport.newBuilder()
            .setTimestamp(System.nanoTime() / 1000L)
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
