package com.himalayandash.app.dash

/**
 * Semantic mapping of Royal Enfield Himalayan 450 handlebar joystick button codes (TLV 0x09 0x00).
 */
sealed class DashButtonEvent(val code: Int) {
    class ZoomIn(code: Int) : DashButtonEvent(code)      // 0x14: Map mode Left
    class ZoomOut(code: Int) : DashButtonEvent(code)     // 0x13: Map mode Right
    class MapDown(code: Int) : DashButtonEvent(code)     // 0x15: Map mode Down
    class NextTrack(code: Int) : DashButtonEvent(code)   // 0x09: Media mode Right
    class PrevTrack(code: Int) : DashButtonEvent(code)   // 0x0A: Media mode Left
    class JoystickIn(code: Int) : DashButtonEvent(code)  // 0x18: Map mode Center (enters Media mode)
    class JoystickBack(code: Int) : DashButtonEvent(code)// 0x12: Back / Exit confirm
    class PlayPause(code: Int) : DashButtonEvent(code)   // 0x05: Media mode Center
    class VolumeUp(code: Int) : DashButtonEvent(code)    // 0x06: Media mode Up
    class VolumeDown(code: Int) : DashButtonEvent(code)  // 0x07: Media mode Down
    class Unknown(code: Int) : DashButtonEvent(code)

    companion object {
        fun fromByte(raw: Byte): DashButtonEvent = fromCode(raw.toInt() and 0xFF)

        fun fromCode(code: Int): DashButtonEvent = when (code) {
            0x14 -> ZoomIn(code)
            0x13 -> ZoomOut(code)
            0x15 -> MapDown(code)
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
