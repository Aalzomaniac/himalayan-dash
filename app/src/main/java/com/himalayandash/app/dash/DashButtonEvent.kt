package com.himalayandash.app.dash

/**
 * Semantic mapping of Royal Enfield Himalayan 450 handlebar joystick button codes (TLV 0x09 0x00).
 */
sealed class DashButtonEvent(val code: Int) {
    class ZoomIn(code: Int) : DashButtonEvent(code)
    class ZoomOut(code: Int) : DashButtonEvent(code)
    class NextTrack(code: Int) : DashButtonEvent(code)
    class PrevTrack(code: Int) : DashButtonEvent(code)
    class JoystickIn(code: Int) : DashButtonEvent(code)
    class JoystickBack(code: Int) : DashButtonEvent(code)
    class PlayPause(code: Int) : DashButtonEvent(code)
    class VolumeUp(code: Int) : DashButtonEvent(code)
    class VolumeDown(code: Int) : DashButtonEvent(code)
    class Unknown(code: Int) : DashButtonEvent(code)

    companion object {
        fun fromByte(raw: Byte): DashButtonEvent = fromCode(raw.toInt() and 0xFF)

        fun fromCode(code: Int): DashButtonEvent = when (code) {
            0x14 -> ZoomIn(code)
            0x13 -> ZoomOut(code)
            0x09 -> NextTrack(code)
            0x0A -> PrevTrack(code)
            0x18 -> JoystickIn(code)
            0x12 -> JoystickBack(code)
            0x05 -> PlayPause(code)
            0x06 -> VolumeUp(code)
            0x07 -> VolumeDown(code)
            else -> Unknown(code)
        }
    }
}
