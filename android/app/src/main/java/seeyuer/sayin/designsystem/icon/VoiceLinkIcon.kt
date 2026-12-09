package seeyuer.sayin.designsystem.icon

import androidx.compose.ui.graphics.vector.ImageVector

/** Feature UI references meaning; upstream icon names remain within the design system. */
enum class VoiceLinkIcon {
    Eraser,
    Input, Computer, Send, TextSend, Pilcrow, CursorText, Microphone, History, Search, Filter, Download, Settings, Scan, Wifi, Check, Alert, Shield, Close, Stop, Clear, ChevronRight, ChevronDown, Cloud, CloudOff, Phone, More, Undo, Redo, Translate, Photo, Copy, Automatic, Ai, ArrowUp, Retry, Clipboard, ClipboardPlain, Plus, ArrowLeft, GripVertical, Share,
    DeviceDesktopCheck, DeviceDesktopMinus, DeviceDesktopPlus, DeviceDesktopPause,
    DeviceDesktopExclamation, DeviceDesktopX, ArrowsLeftRight, Loader2, Radar, Dots, Hourglass, Eye, EyeOff, ArrowsDiagonal,
    Database, Folder, File, ExternalLink, Wallet, Waveform, Upload, InfoCircle, ArrowUpRight, Laptop, Tablet,
    Move, Tap, DoubleTap, LongPress, Broom, HelpCircle, World, AppIcon, Tag, Scale, Activity,
    LetterCase, LayoutGrid, Brush, Crop, RotateClockwise, Rectangle, PhotoEdit;

    val vector: ImageVector
        get() = when (this) {
            Input -> TablerVectors.Keyboard
            Computer -> TablerVectors.Computer
            Laptop -> TablerVectors.Laptop
            Tablet -> TablerVectors.Tablet
            Send -> TablerVectors.Send
            TextSend -> TablerVectors.TextSend
            Pilcrow -> TablerVectors.Pilcrow
            CursorText -> TablerVectors.CursorText
            Microphone -> TablerVectors.Microphone
            History -> TablerVectors.History
            Search -> TablerVectors.Search
            Filter -> TablerVectors.Filter
            Download -> TablerVectors.Download
            Settings -> TablerVectors.Settings
            Scan -> TablerVectors.Scan
            Wifi -> TablerVectors.Wifi
            Check -> TablerVectors.Check
            Alert -> TablerVectors.Alert
            Shield -> TablerVectors.Shield
            Close -> TablerVectors.Close
            Stop -> TablerVectors.Stop
            Clear -> TablerVectors.Clear
            Eraser -> TablerVectors.Eraser
            Broom -> TablerVectors.Broom
            ChevronRight -> TablerVectors.ChevronRight
            ChevronDown -> TablerVectors.ChevronDown
            Cloud -> TablerVectors.Cloud
            CloudOff -> TablerVectors.CloudOff
            Phone -> TablerVectors.Phone
            More -> TablerVectors.More
            Undo -> TablerVectors.Undo
            Redo -> TablerVectors.Redo
            Translate -> TablerVectors.Translate
            Photo -> TablerVectors.Photo
            Copy -> TablerVectors.Copy
            Automatic -> TablerVectors.Automatic
            Ai -> TablerVectors.Ai
            ArrowUp -> TablerVectors.ArrowUp
            Retry -> TablerVectors.Retry
            Clipboard -> TablerVectors.Clipboard
            ClipboardPlain -> TablerVectors.ClipboardPlain
            Plus -> TablerVectors.Plus
            ArrowLeft -> TablerVectors.ArrowLeft
            GripVertical -> TablerVectors.GripVertical
            Share -> TablerVectors.Share
            DeviceDesktopCheck -> TablerVectors.DeviceDesktopCheck
            DeviceDesktopMinus -> TablerVectors.DeviceDesktopMinus
            DeviceDesktopPlus -> TablerVectors.DeviceDesktopPlus
            DeviceDesktopPause -> TablerVectors.DeviceDesktopPause
            DeviceDesktopExclamation -> TablerVectors.DeviceDesktopExclamation
            DeviceDesktopX -> TablerVectors.DeviceDesktopX
            ArrowsLeftRight -> TablerVectors.ArrowsLeftRight
            Loader2 -> TablerVectors.Loader2
            Radar -> TablerVectors.Radar
            Dots -> TablerVectors.Dots
            Hourglass -> TablerVectors.Hourglass
            Eye -> TablerVectors.Eye
            EyeOff -> TablerVectors.EyeOff
            ArrowsDiagonal -> TablerVectors.ArrowsDiagonal
            Database -> TablerVectors.Database
            Folder -> TablerVectors.Folder
            File -> TablerVectors.File
            ExternalLink -> TablerVectors.ExternalLink
            Wallet -> TablerVectors.Wallet
            Waveform -> TablerVectors.Waveform
            Upload -> TablerVectors.Upload
            InfoCircle -> TablerVectors.InfoCircle
            ArrowUpRight -> TablerVectors.ArrowUpRight
            Move -> TablerVectors.Move
            Tap -> TablerVectors.Tap
            DoubleTap -> TablerVectors.DoubleTap
            LongPress -> TablerVectors.LongPress
            HelpCircle -> TablerVectors.HelpCircle
            World -> TablerVectors.World
            AppIcon -> TablerVectors.AppIcon
            Tag -> TablerVectors.Tag
            Scale -> TablerVectors.Scale
            Activity -> TablerVectors.Activity
            LetterCase -> TablerVectors.LetterCase
            LayoutGrid -> TablerVectors.LayoutGrid
            Brush -> TablerVectors.Brush
            Crop -> TablerVectors.Crop
            RotateClockwise -> TablerVectors.RotateClockwise
            Rectangle -> TablerVectors.Rectangle
            PhotoEdit -> TablerVectors.PhotoEdit
        }
}
