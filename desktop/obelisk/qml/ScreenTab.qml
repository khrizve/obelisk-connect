import QtQuick
import QtQuick.Controls
import Obelisk

// Port of lib/widgets/screen_tab.dart. Toggles the phone's screen mirror
// on/off and renders incoming JPEG frames from towerServer.frameReceived.
Column {
    id: root
    spacing: 0

    property bool mirroring: false
    property bool awaitingApproval: false
    property bool hasSource: false
    property bool fullscreenMode: false
    property bool hudVisible: false
    property bool h264Active: false
    property int displayFps: 0
    property int _fpsFrames: 0
    property string errorText: ""

    property int frameRevision: 0

    signal toggleFullscreenRequested()
    signal exitFullscreenRequested()

    Timer {
        id: fpsTimer
        interval: 1000
        repeat: true
        running: root.mirroring
        onTriggered: {
            root.displayFps = root._fpsFrames;
            root._fpsFrames = 0;
        }
    }

    Timer {
        id: hudHideTimer
        interval: 2200
        onTriggered: root.hudVisible = false
    }

    onFullscreenModeChanged: {
        if (root.fullscreenMode) {
            root.hudVisible = true;
            hudHideTimer.restart();
        } else {
            hudHideTimer.stop();
            root.hudVisible = false;
        }
    }

    Connections {
        target: towerServer
        function onScreenApprovalPending() {
            root.awaitingApproval = true;
            root.errorText = "";
        }
        function onFrameReceived(jpegBytes, w, h) {
            // FrameImageProvider's backing QImage is already updated in
            // C++ (main.cpp connects this same signal). Here we just bump
            // the query string so the Image element re-fetches from
            // image://frames/current instead of serving its cached copy.
            root.awaitingApproval = false;
            root.hasSource = true;
            root.h264Active = false;
            root.errorText = "";
            root.frameRevision += 1;
            root._fpsFrames += 1;
        }
        function onFrameDecoded(w, h) {
            root.awaitingApproval = false;
            root.hasSource = true;
            root.h264Active = true;
            root.errorText = "";
            root.frameRevision += 1;
            root._fpsFrames += 1;
        }
        function onErrorOccurred(message) {
            root.awaitingApproval = false;
            root.errorText = message;
            root.mirroring = false;
            root.h264Active = false;
            root.displayFps = 0;
            root._fpsFrames = 0;
            root.frameRevision = 0;
        }
        function onStatusChanged() {
            if (!towerServer.isBound) {
                root.mirroring = false;
                root.awaitingApproval = false;
                root.hasSource = false;
                root.h264Active = false;
                root.displayFps = 0;
                root._fpsFrames = 0;
                root.frameRevision = 0;
                if (root.fullscreenMode)
                    root.exitFullscreenRequested();
            }
        }
    }

    function toggle() {
        root.mirroring = !root.mirroring;
        root.errorText = "";
        if (root.mirroring) {
            root.displayFps = 0;
            root._fpsFrames = 0;
            towerServer.startScreen();
        } else {
            root.awaitingApproval = false;
            root.h264Active = false;
            root.displayFps = 0;
            root._fpsFrames = 0;
            towerServer.stopScreen();
            root.frameRevision = 0;
            if (root.fullscreenMode)
                root.exitFullscreenRequested();
        }
    }

    function switchSource() {
        root.mirroring = true;
        root.awaitingApproval = true;
        root.errorText = "";
        root.frameRevision = 0;
        towerServer.changeScreen();
    }

    Component.onDestruction: {
        if (root.mirroring)
            towerServer.stopScreen();
    }

    // --- Header bar ------------------------------------------------
    Rectangle {
        visible: !root.fullscreenMode
        width: root.width
        height: visible ? 56 : 0
        color: Theme.abyss
        border.width: 0

        Rectangle {
            anchors.bottom: parent.bottom
            width: parent.width
            height: 1
            color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.4)
        }

        Row {
            anchors.verticalCenter: parent.verticalCenter
            anchors.left: parent.left
            anchors.leftMargin: 16
            spacing: 10

            Rectangle {
                width: 32; height: 32; radius: 8
                color: Theme.panelAlt
                anchors.verticalCenter: parent.verticalCenter
                Text {
                    anchors.centerIn: parent
                    text: "\uD83D\uDCF1" // smartphone glyph, stand-in for Icons.smartphone
                    color: Theme.gold
                    font.pixelSize: 15
                }
            }

            Text {
                anchors.verticalCenter: parent.verticalCenter
                text: "Screen"
                color: Theme.textPrimary
                font.bold: true
                font.pixelSize: 16
                font.family: Theme.bodyFont
            }

            Rectangle {
                visible: root.mirroring && root.frameRevision > 0
                anchors.verticalCenter: parent.verticalCenter
                radius: 10
                color: Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.15)
                border.color: Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.5)
                border.width: 1
                width: liveRow.implicitWidth + 16
                height: liveRow.implicitHeight + 6

                Row {
                    id: liveRow
                    anchors.centerIn: parent
                    spacing: 4
                    Rectangle { width: 8; height: 8; radius: 4; color: Theme.blood; anchors.verticalCenter: parent.verticalCenter }
                    Text {
                        text: root.displayFps > 0 ? ("LIVE \u00B7 " + root.displayFps + " FPS") : "LIVE"
                        color: Theme.blood
                        font.pixelSize: 10
                        font.bold: true
                    }
                }
            }
        }

        Row {
            anchors.verticalCenter: parent.verticalCenter
            anchors.right: parent.right
            anchors.rightMargin: 16
            spacing: 10

            Rectangle {
                id: qualitySelector
                anchors.verticalCenter: parent.verticalCenter
                height: 32
                width: qualityRow.implicitWidth + 6
                radius: 10
                color: Theme.panel
                border.width: 1
                border.color: Theme.panelBorder

                Row {
                    id: qualityRow
                    anchors.centerIn: parent
                    spacing: 2

                    Repeater {
                        model: [
                            { id: "auto", label: "Auto" },
                            { id: "hd", label: "HD" },
                            { id: "low", label: "Low" }
                        ]

                        delegate: Rectangle {
                            id: segPill
                            required property var modelData
                            readonly property bool selected: towerServer.screenQuality === modelData.id

                            height: 26
                            width: segText.implicitWidth + 16
                            radius: 8
                            color: selected ? Theme.arcane : (segMouse.containsMouse ? Theme.panelAlt : "transparent")

                            Text {
                                id: segText
                                anchors.centerIn: parent
                                text: segPill.modelData.label
                                color: segPill.selected ? "white" : Theme.textMuted
                                font.family: Theme.bodyFont
                                font.pixelSize: 12
                                font.weight: segPill.selected ? Font.DemiBold : Font.Normal
                            }

                            MouseArea {
                                id: segMouse
                                anchors.fill: parent
                                hoverEnabled: true
                                cursorShape: Qt.PointingHandCursor
                                onClicked: towerServer.setScreenQuality(segPill.modelData.id)
                            }
                        }
                    }
                }

                HoverHandler { id: qualityHover }
                ToolTip.visible: qualityHover.hovered
                ToolTip.delay: 400
                ToolTip.text: "Auto adapts bitrate/fps \u00B7 HD = 1600p 60fps \u00B7 Low = 2.4 GHz 30fps"
            }

            Button {
                visible: root.mirroring
                text: "\u26F6 Fullscreen"
                onClicked: root.toggleFullscreenRequested()

                background: Rectangle {
                    radius: 12
                    color: Theme.panelAlt
                    border.width: 1
                    border.color: Theme.panelBorder
                }
                contentItem: Text {
                    text: parent.text
                    color: Theme.textPrimary
                    font.weight: Font.DemiBold
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                    leftPadding: 12
                    rightPadding: 12
                }
            }

            Button {
                visible: towerServer.isBound && (root.mirroring || root.hasSource)
                text: "\u21C4 Switch Source"
                onClicked: root.switchSource()

                background: Rectangle {
                    radius: 12
                    color: Theme.panelAlt
                    border.width: 1
                    border.color: Theme.panelBorder
                }
                contentItem: Text {
                    text: parent.text
                    color: Theme.goldBright
                    font.weight: Font.DemiBold
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                    leftPadding: 12
                    rightPadding: 12
                }
            }

            Button {
                text: root.mirroring ? "\u25A0 Stop Mirroring" : "\u25B6 Start Mirroring"
                onClicked: root.toggle()

                background: Rectangle {
                    radius: 12
                    color: root.mirroring ? Theme.blood : Theme.arcane
                }
                contentItem: Text {
                    text: parent.text
                    color: "white"
                    font.weight: Font.DemiBold
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                }
            }
        }
    }

    // --- Screen surface ---------------------------------------------
    Rectangle {
        width: root.width
        height: root.height - (root.fullscreenMode ? 0 : 56)
        color: "black"
        radius: root.fullscreenMode ? 0 : 16
        clip: true
        border.width: root.fullscreenMode ? 0 : 1.5
        border.color: root.mirroring && root.frameRevision > 0
                      ? Qt.rgba(Theme.arcane.r, Theme.arcane.g, Theme.arcane.b, 0.5)
                      : Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.4)

        Image {
            id: frameImage
            anchors.fill: parent
            anchors.margins: root.fullscreenMode ? 0 : 16
            fillMode: Image.PreserveAspectFit
            asynchronous: false
            cache: false
            smooth: true
            mipmap: true
            source: root.frameRevision > 0 ? "image://frames/current?r=" + root.frameRevision : ""
            visible: root.mirroring && root.frameRevision > 0
        }

        MouseArea {
            anchors.fill: parent
            hoverEnabled: true
            z: 1
            onDoubleClicked: {
                if (root.mirroring || root.fullscreenMode)
                    root.toggleFullscreenRequested();
            }
            onPositionChanged: {
                if (root.fullscreenMode) {
                    root.hudVisible = true;
                    if (!hudHover.hovered)
                        hudHideTimer.restart();
                }
            }
        }

        Rectangle {
            id: fullscreenHud
            z: 10
            anchors.top: parent.top
            anchors.topMargin: 18
            anchors.horizontalCenter: parent.horizontalCenter
            width: hudRow.implicitWidth + 24
            height: hudRow.implicitHeight + 16
            radius: 14
            color: Qt.rgba(Theme.abyss.r, Theme.abyss.g, Theme.abyss.b, 0.88)
            border.width: 1
            border.color: Theme.panelBorder
            visible: root.fullscreenMode && opacity > 0.01
            opacity: (root.fullscreenMode && root.hudVisible) ? 1.0 : 0.0

            Behavior on opacity { NumberAnimation { duration: 180 } }

            HoverHandler {
                id: hudHover
                onHoveredChanged: {
                    if (hovered) {
                        hudHideTimer.stop();
                        root.hudVisible = true;
                    } else if (root.fullscreenMode) {
                        hudHideTimer.restart();
                    }
                }
            }

            Row {
                id: hudRow
                anchors.centerIn: parent
                spacing: 10

                Rectangle {
                    visible: root.mirroring && root.frameRevision > 0
                    anchors.verticalCenter: parent.verticalCenter
                    radius: 10
                    color: Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.15)
                    border.color: Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.5)
                    border.width: 1
                    width: hudLiveRow.implicitWidth + 16
                    height: hudLiveRow.implicitHeight + 6

                    Row {
                        id: hudLiveRow
                        anchors.centerIn: parent
                        spacing: 4
                        Rectangle { width: 8; height: 8; radius: 4; color: Theme.blood; anchors.verticalCenter: parent.verticalCenter }
                        Text {
                        text: root.displayFps > 0 ? ("LIVE \u00B7 " + root.displayFps + " FPS") : "LIVE"
                        color: Theme.blood
                        font.pixelSize: 10
                        font.bold: true
                    }
                    }
                }

                Button {
                    text: "\u21C4 Switch Source"
                    onClicked: root.switchSource()
                    background: Rectangle {
                        radius: 10
                        color: Theme.panelAlt
                        border.width: 1
                        border.color: Theme.panelBorder
                    }
                    contentItem: Text {
                        text: parent.text
                        color: Theme.goldBright
                        font.weight: Font.DemiBold
                        horizontalAlignment: Text.AlignHCenter
                        verticalAlignment: Text.AlignVCenter
                        leftPadding: 12
                        rightPadding: 12
                    }
                }

                Button {
                    text: "\u25A0 Stop"
                    onClicked: root.toggle()
                    background: Rectangle {
                        radius: 10
                        color: Theme.blood
                    }
                    contentItem: Text {
                        text: parent.text
                        color: "white"
                        font.weight: Font.DemiBold
                        horizontalAlignment: Text.AlignHCenter
                        verticalAlignment: Text.AlignVCenter
                        leftPadding: 12
                        rightPadding: 12
                    }
                }

                Button {
                    text: "\u2715 Exit (Esc)"
                    onClicked: root.exitFullscreenRequested()
                    background: Rectangle {
                        radius: 10
                        color: Theme.panelAlt
                        border.width: 1
                        border.color: Theme.panelBorder
                    }
                    contentItem: Text {
                        text: parent.text
                        color: Theme.textPrimary
                        font.weight: Font.DemiBold
                        horizontalAlignment: Text.AlignHCenter
                        verticalAlignment: Text.AlignVCenter
                        leftPadding: 12
                        rightPadding: 12
                    }
                }
            }
        }

        Column {
            anchors.centerIn: parent
            spacing: 12
            visible: root.mirroring && root.frameRevision === 0 && root.errorText.length === 0

            BusyIndicator {
                anchors.horizontalCenter: parent.horizontalCenter
                running: parent.visible
            }

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                visible: root.awaitingApproval
                text: "Approve screen sharing on your phone\u2026"
                font.italic: true
                font.family: Theme.bodyFont
                font.pixelSize: 13
                color: Theme.goldBright
            }
        }

        Column {
            anchors.centerIn: parent
            spacing: 14
            width: parent.width - 64
            visible: !root.mirroring || (root.errorText.length > 0 && root.frameRevision === 0)

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: root.errorText.length > 0 ? "\u26A0" : "\uD83D\uDC41"
                font.pixelSize: 34
                color: root.errorText.length > 0 ? Theme.blood : Theme.textMuted
            }

            Text {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.WordWrap
                text: root.errorText.length > 0
                      ? root.errorText
                      : "The far-seeing rests. Press \u201cStart Mirroring\u201d to gaze upon the device."
                font.italic: true
                font.family: Theme.bodyFont
                color: root.errorText.length > 0 ? Theme.blood : Theme.textMuted
            }
        }
    }
}
