package seeyuer.sayin.designsystem.icon

import androidx.compose.ui.graphics.vector.ImageVector
import com.iconkit.core.KitIcons
import com.iconkit.custom.DesktopInputClear
import com.iconkit.custom.DesktopInputEnter
import com.iconkit.custom.Outline
import com.iconkit.custom.StopwatchSend
import com.iconkit.tabler.outline.Activity
import com.iconkit.tabler.outline.AlertTriangle
import com.iconkit.tabler.outline.ArrowBackUp
import com.iconkit.tabler.outline.ArrowForwardUp
import com.iconkit.tabler.outline.ArrowLeft
import com.iconkit.tabler.outline.ArrowUpRight
import com.iconkit.tabler.outline.ArrowsDiagonal
import com.iconkit.tabler.outline.ArrowsLeftRight
import com.iconkit.tabler.outline.ArrowsMove
import com.iconkit.tabler.outline.Bolt
import com.iconkit.tabler.outline.BookmarkPlus
import com.iconkit.tabler.outline.Check
import com.iconkit.tabler.outline.ChevronDown
import com.iconkit.tabler.outline.ChevronRight
import com.iconkit.tabler.outline.CircleDot
import com.iconkit.tabler.outline.CirclesRelation
import com.iconkit.tabler.outline.Clipboard
import com.iconkit.tabler.outline.ClipboardText
import com.iconkit.tabler.outline.Clock
import com.iconkit.tabler.outline.Cloud
import com.iconkit.tabler.outline.CloudOff
import com.iconkit.tabler.outline.Copy
import com.iconkit.tabler.outline.CursorText
import com.iconkit.tabler.outline.Database
import com.iconkit.tabler.outline.DeviceDesktop
import com.iconkit.tabler.outline.DeviceDesktopCheck
import com.iconkit.tabler.outline.DeviceDesktopExclamation
import com.iconkit.tabler.outline.DeviceDesktopMinus
import com.iconkit.tabler.outline.DeviceDesktopPause
import com.iconkit.tabler.outline.DeviceDesktopPlus
import com.iconkit.tabler.outline.DeviceDesktopX
import com.iconkit.tabler.outline.DeviceLaptop
import com.iconkit.tabler.outline.DeviceMobile
import com.iconkit.tabler.outline.DeviceTablet
import com.iconkit.tabler.outline.Dots
import com.iconkit.tabler.outline.DotsVertical
import com.iconkit.tabler.outline.Download
import com.iconkit.tabler.outline.Eraser
import com.iconkit.tabler.outline.ExternalLink
import com.iconkit.tabler.outline.Eye
import com.iconkit.tabler.outline.EyeOff
import com.iconkit.tabler.outline.File
import com.iconkit.tabler.outline.Filter
import com.iconkit.tabler.outline.Folder
import com.iconkit.tabler.outline.GripVertical
import com.iconkit.tabler.outline.HelpCircle
import com.iconkit.tabler.outline.History
import com.iconkit.tabler.outline.Hourglass
import com.iconkit.tabler.outline.InfoCircle
import com.iconkit.tabler.outline.Keyboard
import com.iconkit.tabler.outline.Language
import com.iconkit.tabler.outline.LayoutGrid
import com.iconkit.tabler.outline.LetterCase
import com.iconkit.tabler.outline.Loader2
import com.iconkit.tabler.outline.Microphone
import com.iconkit.tabler.outline.Outline
import com.iconkit.tabler.outline.Pencil
import com.iconkit.tabler.outline.Photo
import com.iconkit.tabler.outline.Pilcrow
import com.iconkit.tabler.outline.PlayerStop
import com.iconkit.tabler.outline.Plus
import com.iconkit.tabler.outline.Radar
import com.iconkit.tabler.outline.Refresh
import com.iconkit.tabler.outline.Scale
import com.iconkit.tabler.outline.Scan
import com.iconkit.tabler.outline.Search
import com.iconkit.tabler.outline.Send
import com.iconkit.tabler.outline.Settings
import com.iconkit.tabler.outline.ShieldLock
import com.iconkit.tabler.outline.Tag
import com.iconkit.tabler.outline.Trash
import com.iconkit.tabler.outline.Upload
import com.iconkit.tabler.outline.Wallet
import com.iconkit.tabler.outline.Waveform
import com.iconkit.tabler.outline.Wifi
import com.iconkit.tabler.outline.World
import com.iconkit.tabler.outline.X

/** Feature UI references meaning; upstream icon names remain within the design system. */
enum class SayInIcon {
    Eraser,
    Input, Computer, Send, TextSend, Pilcrow, CursorText, Microphone, History, Search, Filter, Download, Settings, Scan, Wifi, Check, Alert, Shield, Close, Stop, Clear, ChevronRight, ChevronDown, Cloud, CloudOff, Phone, More, Undo, Redo, Translate, Photo, Copy, Automatic, Ai, Retry, Clipboard, ClipboardPlain, Plus, ArrowLeft, GripVertical, Share,
    DeviceDesktopCheck, DeviceDesktopMinus, DeviceDesktopPlus, DeviceDesktopPause,
    DesktopInputClear, DesktopInputEnter, StopwatchSend,
    DeviceDesktopExclamation, DeviceDesktopX, ArrowsLeftRight, Loader2, Radar, Dots, Hourglass, Eye, EyeOff, ArrowsDiagonal,
    Database, Folder, File, ExternalLink, Wallet, Waveform, Upload, InfoCircle, ArrowUpRight, Laptop, Tablet,
    Move, Tap, DoubleTap, LongPress, Broom, HelpCircle, World, AppIcon, Tag, Scale, Activity,
    LetterCase, LayoutGrid, Pencil, BookmarkPlus;

    val vector: ImageVector
        get() = when (this) {
            Input -> KitIcons.Tabler.Outline.Keyboard
            Computer -> KitIcons.Tabler.Outline.DeviceDesktop
            Laptop -> KitIcons.Tabler.Outline.DeviceLaptop
            Tablet -> KitIcons.Tabler.Outline.DeviceTablet
            Send -> KitIcons.Tabler.Outline.Send
            TextSend -> SayInCustomVectors.TextSend
            Pilcrow -> KitIcons.Tabler.Outline.Pilcrow
            CursorText -> KitIcons.Tabler.Outline.CursorText
            Microphone -> KitIcons.Tabler.Outline.Microphone
            History -> KitIcons.Tabler.Outline.History
            Search -> KitIcons.Tabler.Outline.Search
            Filter -> KitIcons.Tabler.Outline.Filter
            Download -> KitIcons.Tabler.Outline.Download
            Settings -> KitIcons.Tabler.Outline.Settings
            Scan -> KitIcons.Tabler.Outline.Scan
            Wifi -> KitIcons.Tabler.Outline.Wifi
            Check -> KitIcons.Tabler.Outline.Check
            Alert -> KitIcons.Tabler.Outline.AlertTriangle
            Shield -> KitIcons.Tabler.Outline.ShieldLock
            Close -> KitIcons.Tabler.Outline.X
            Stop -> KitIcons.Tabler.Outline.PlayerStop
            Clear -> KitIcons.Tabler.Outline.Trash
            Eraser -> KitIcons.Tabler.Outline.Eraser
            Broom -> SayInCustomVectors.Broom
            ChevronRight -> KitIcons.Tabler.Outline.ChevronRight
            ChevronDown -> KitIcons.Tabler.Outline.ChevronDown
            Cloud -> KitIcons.Tabler.Outline.Cloud
            CloudOff -> KitIcons.Tabler.Outline.CloudOff
            Phone -> KitIcons.Tabler.Outline.DeviceMobile
            More -> KitIcons.Tabler.Outline.DotsVertical
            Undo -> KitIcons.Tabler.Outline.ArrowBackUp
            Redo -> KitIcons.Tabler.Outline.ArrowForwardUp
            Translate -> KitIcons.Tabler.Outline.Language
            Photo -> KitIcons.Tabler.Outline.Photo
            Copy -> KitIcons.Tabler.Outline.Copy
            Automatic -> KitIcons.Tabler.Outline.Bolt
            Ai -> SayInCustomVectors.Ai
            Retry -> KitIcons.Tabler.Outline.Refresh
            Clipboard -> KitIcons.Tabler.Outline.ClipboardText
            ClipboardPlain -> KitIcons.Tabler.Outline.Clipboard
            Plus -> KitIcons.Tabler.Outline.Plus
            ArrowLeft -> KitIcons.Tabler.Outline.ArrowLeft
            GripVertical -> KitIcons.Tabler.Outline.GripVertical
            Share -> SayInCustomVectors.Share
            DeviceDesktopCheck -> KitIcons.Tabler.Outline.DeviceDesktopCheck
            DesktopInputClear -> KitIcons.Custom.Outline.DesktopInputClear
            DesktopInputEnter -> KitIcons.Custom.Outline.DesktopInputEnter
            StopwatchSend -> KitIcons.Custom.Outline.StopwatchSend
            DeviceDesktopMinus -> KitIcons.Tabler.Outline.DeviceDesktopMinus
            DeviceDesktopPlus -> KitIcons.Tabler.Outline.DeviceDesktopPlus
            DeviceDesktopPause -> KitIcons.Tabler.Outline.DeviceDesktopPause
            DeviceDesktopExclamation -> KitIcons.Tabler.Outline.DeviceDesktopExclamation
            DeviceDesktopX -> KitIcons.Tabler.Outline.DeviceDesktopX
            ArrowsLeftRight -> KitIcons.Tabler.Outline.ArrowsLeftRight
            Loader2 -> KitIcons.Tabler.Outline.Loader2
            Radar -> KitIcons.Tabler.Outline.Radar
            Dots -> KitIcons.Tabler.Outline.Dots
            Hourglass -> KitIcons.Tabler.Outline.Hourglass
            Eye -> KitIcons.Tabler.Outline.Eye
            EyeOff -> KitIcons.Tabler.Outline.EyeOff
            ArrowsDiagonal -> KitIcons.Tabler.Outline.ArrowsDiagonal
            Database -> KitIcons.Tabler.Outline.Database
            Folder -> KitIcons.Tabler.Outline.Folder
            File -> KitIcons.Tabler.Outline.File
            ExternalLink -> KitIcons.Tabler.Outline.ExternalLink
            Wallet -> KitIcons.Tabler.Outline.Wallet
            Waveform -> KitIcons.Tabler.Outline.Waveform
            Upload -> KitIcons.Tabler.Outline.Upload
            InfoCircle -> KitIcons.Tabler.Outline.InfoCircle
            ArrowUpRight -> KitIcons.Tabler.Outline.ArrowUpRight
            Move -> KitIcons.Tabler.Outline.ArrowsMove
            Tap -> KitIcons.Tabler.Outline.CircleDot
            DoubleTap -> KitIcons.Tabler.Outline.CirclesRelation
            LongPress -> KitIcons.Tabler.Outline.Clock
            HelpCircle -> KitIcons.Tabler.Outline.HelpCircle
            World -> KitIcons.Tabler.Outline.World
            AppIcon -> SayInCustomVectors.AppIcon
            Tag -> KitIcons.Tabler.Outline.Tag
            Scale -> KitIcons.Tabler.Outline.Scale
            Activity -> KitIcons.Tabler.Outline.Activity
            LetterCase -> KitIcons.Tabler.Outline.LetterCase
            LayoutGrid -> KitIcons.Tabler.Outline.LayoutGrid
            Pencil -> KitIcons.Tabler.Outline.Pencil
            BookmarkPlus -> KitIcons.Tabler.Outline.BookmarkPlus
        }
}
