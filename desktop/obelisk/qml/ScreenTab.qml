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
    property bool controlEnabled: true
    property bool controlHintDismissed: false
    readonly property bool controlActive: root.mirroring && root.frameRevision > 0 && root.controlEnabled && towerServer.remoteControlAvailable
    property int displayFps: 0
    property int _fpsFrames: 0
    property double _lastWheelMs: 0
    property string errorText: ""

    property int frameRevision: 0

    signal toggleFullscreenRequested()
    signal exitFullscreenRequested()

    function mapToPhone(mx, my) {
        var pw = frameImage.paintedWidth;
        var ph = frameImage.paintedHeight;
        if (pw <= 0 || ph <= 0)
            return { inside: false, x: 0, y: 0 };
        var left = frameImage.x + (frameImage.width - pw) * 0.5;
        var top = frameImage.y + (frameImage.height - ph) * 0.5;
        var inside = (mx >= left && mx <= left + pw && my >= top && my <= top + ph);
        return {
            inside: inside,
            x: Math.max(0, Math.min(1, (mx - left) / pw)),
            y: Math.max(0, Math.min(1, (my - top) / ph))
        };
    }

    function showTapRipple(mx, my) {
        tapRipple.x = mx - tapRipple.width * 0.5;
        tapRipple.y = my - tapRipple.height * 0.5;
        tapRippleAnim.restart();
    }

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
                id: controlToggleBtn
                visible: root.mirroring
                text: (root.controlEnabled && towerServer.remoteControlAvailable)
                      ? "\uD83D\uDDB1 Control ON"
                      : "\uD83D\uDDB1 Control"
                onClicked: {
                    root.controlEnabled = !root.controlEnabled;
                    if (root.controlEnabled)
                        root.controlHintDismissed = false;
                }

                background: Rectangle {
                    radius: 12
                    color: (root.controlEnabled && towerServer.remoteControlAvailable)
                           ? Theme.arcane
                           : Theme.panelAlt
                    border.width: (root.controlEnabled && towerServer.remoteControlAvailable) ? 0 : 1
                    border.color: root.controlEnabled ? Theme.gold : Theme.panelBorder
                }
                contentItem: Text {
                    text: parent.text
                    color: (root.controlEnabled && towerServer.remoteControlAvailable)
                           ? "white"
                           : (root.controlEnabled ? Theme.goldBright : Theme.textMuted)
                    font.weight: Font.DemiBold
                    horizontalAlignment: Text.AlignHCenter
                    verticalAlignment: Text.AlignVCenter
                    leftPadding: 12
                    rightPadding: 12
                }

                HoverHandler { id: controlBtnHover }
                ToolTip.visible: controlBtnHover.hovered
                ToolTip.delay: 350
                ToolTip.text: towerServer.remoteControlAvailable
                              ? (root.controlEnabled
                                 ? "Remote Control active \u00B7 click/drag/scroll/type, right-click = Back, middle-click = Home"
                                 : "Click to enable Remote Control")
                              : "Enable Remote Control in your phone's Rites tab (Accessibility)"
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

        Item {
            id: screenKeyTarget
            anchors.fill: parent
            focus: root.visible && root.controlActive

            Keys.onPressed: function(event) {
                if (!root.controlActive)
                    return;
                if (event.key === Qt.Key_Backspace) {
                    towerServer.sendInputKey("backspace");
                    event.accepted = true;
                } else if (event.key === Qt.Key_Return || event.key === Qt.Key_Enter) {
                    towerServer.sendInputKey("enter");
                    event.accepted = true;
                } else if (event.key === Qt.Key_Escape && !root.fullscreenMode) {
                    towerServer.sendInputNav("back");
                    event.accepted = true;
                } else if (event.text && event.text.length > 0 &&
                           !(event.modifiers & (Qt.ControlModifier | Qt.AltModifier | Qt.MetaModifier))) {
                    towerServer.sendInputText(event.text);
                    event.accepted = true;
                }
            }
        }

        MouseArea {
            id: screenMouseArea
            anchors.fill: parent
            hoverEnabled: true
            acceptedButtons: Qt.LeftButton | Qt.RightButton | Qt.MiddleButton
            cursorShape: root.controlActive ? Qt.PointingHandCursor : Qt.ArrowCursor
            z: 1

            property bool trackingTouch: false
            property real pressX: 0
            property real pressY: 0
            property double pressTimeMs: 0
            property var pressNorm: null

            onPressed: function(mouse) {
                screenKeyTarget.forceActiveFocus();
                trackingTouch = false;
                if (mouse.button === Qt.LeftButton && root.controlActive) {
                    var p = root.mapToPhone(mouse.x, mouse.y);
                    if (p.inside) {
                        trackingTouch = true;
                        pressX = mouse.x;
                        pressY = mouse.y;
                        pressTimeMs = Date.now();
                        pressNorm = p;
                    }
                }
            }
            onReleased: function(mouse) {
                if (!trackingTouch || mouse.button !== Qt.LeftButton)
                    return;
                trackingTouch = false;
                if (!root.controlActive || !pressNorm)
                    return;
                var p2 = root.mapToPhone(mouse.x, mouse.y);
                var dx = mouse.x - pressX;
                var dy = mouse.y - pressY;
                var dist = Math.hypot(dx, dy);
                var elapsed = Date.now() - pressTimeMs;
                if (dist < 10) {
                    var tapDur = (elapsed >= 420) ? Math.min(elapsed, 1200) : 45;
                    towerServer.sendInputTap(pressNorm.x, pressNorm.y, tapDur);
                    root.showTapRipple(mouse.x, mouse.y);
                } else {
                    var swipeDur = Math.max(80, Math.min(elapsed, 800));
                    towerServer.sendInputSwipe(pressNorm.x, pressNorm.y, p2.x, p2.y, swipeDur);
                }
            }
            onCanceled: {
                trackingTouch = false;
            }
            onClicked: function(mouse) {
                if (!root.controlActive)
                    return;
                var p = root.mapToPhone(mouse.x, mouse.y);
                if (!p.inside)
                    return;
                if (mouse.button === Qt.RightButton) {
                    towerServer.sendInputNav("back");
                } else if (mouse.button === Qt.MiddleButton) {
                    towerServer.sendInputNav("home");
                }
            }
            onDoubleClicked: function(mouse) {
                if (mouse.button !== Qt.LeftButton)
                    return;
                var p = root.mapToPhone(mouse.x, mouse.y);
                if (!root.controlActive || !p.inside) {
                    if (root.mirroring || root.fullscreenMode)
                        root.toggleFullscreenRequested();
                }
            }
            onWheel: function(wheel) {
                if (!root.controlActive)
                    return;
                var p = root.mapToPhone(wheel.x, wheel.y);
                if (!p.inside)
                    return;
                var now = Date.now();
                if (now - root._lastWheelMs < 120)
                    return;
                root._lastWheelMs = now;
                towerServer.sendInputScroll(p.x, p.y, wheel.angleDelta.x, wheel.angleDelta.y);
            }
            onPositionChanged: {
                if (root.fullscreenMode) {
                    root.hudVisible = true;
                    if (!hudHover.hovered && !navPillHover.hovered)
                        hudHideTimer.restart();
                }
            }
        }

        Rectangle {
            id: tapRipple
            z: 5
            width: 34
            height: 34
            radius: 17
            color: Qt.rgba(Theme.goldBright.r, Theme.goldBright.g, Theme.goldBright.b, 0.25)
            border.width: 2
            border.color: Theme.goldBright
            opacity: 0
            scale: 0.4
            visible: opacity > 0.01

            ParallelAnimation {
                id: tapRippleAnim
                NumberAnimation { target: tapRipple; property: "scale"; from: 0.35; to: 1.35; duration: 240; easing.type: Easing.OutCubic }
                NumberAnimation { target: tapRipple; property: "opacity"; from: 0.9; to: 0.0; duration: 260; easing.type: Easing.OutQuad }
            }
        }

        Rectangle {
            id: androidNavPill
            z: 8
            anchors.bottom: parent.bottom
            anchors.bottomMargin: 12
            anchors.horizontalCenter: parent.horizontalCenter
            width: navPillRow.implicitWidth + 16
            height: navPillRow.implicitHeight + 10
            radius: 14
            color: Qt.rgba(Theme.abyss.r, Theme.abyss.g, Theme.abyss.b, 0.88)
            border.width: 1
            border.color: Theme.panelBorder
            visible: root.controlActive && (!root.fullscreenMode || opacity > 0.01)
            opacity: (!root.fullscreenMode || root.hudVisible) ? 1.0 : 0.0
            Behavior on opacity { NumberAnimation { duration: 180 } }

            HoverHandler {
                id: navPillHover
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
                id: navPillRow
                anchors.centerIn: parent
                spacing: 6

                Repeater {
                    model: [
                        { key: "back", label: "\u25C1 Back" },
                        { key: "home", label: "\u25CB Home" },
                        { key: "recents", label: "\u25A2 Recents" },
                        { key: "notifications", label: "\u25BE Shade" }
                    ]
                    delegate: Button {
                        required property var modelData
                        text: modelData.label
                        onClicked: towerServer.sendInputNav(modelData.key)
                        background: Rectangle {
                            radius: 9
                            color: parent.hovered ? Theme.panelAlt : "transparent"
                        }
                        contentItem: Text {
                            text: parent.text
                            color: Theme.textPrimary
                            font.family: Theme.bodyFont
                            font.pixelSize: 12
                            font.weight: Font.DemiBold
                            leftPadding: 10
                            rightPadding: 10
                            topPadding: 5
                            bottomPadding: 5
                        }
                    }
                }
            }
        }

        Rectangle {
            id: controlHintPill
            z: 8
            visible: root.mirroring && root.frameRevision > 0 && root.controlEnabled
                     && !towerServer.remoteControlAvailable && !root.fullscreenMode && !root.controlHintDismissed
            anchors.bottom: parent.bottom
            anchors.bottomMargin: 12
            anchors.horizontalCenter: parent.horizontalCenter
            width: controlHintRow.implicitWidth + 24
            height: controlHintRow.implicitHeight + 12
            radius: 12
            color: Qt.rgba(Theme.abyss.r, Theme.abyss.g, Theme.abyss.b, 0.9)
            border.width: 1
            border.color: Theme.panelBorder

            Row {
                id: controlHintRow
                anchors.centerIn: parent
                spacing: 10
                Text {
                    text: "Enable Remote Control in your phone\u2019s Rites tab (Accessibility) to click, swipe, and type from PC."
                    color: Theme.textMuted
                    font.family: Theme.bodyFont
                    font.pixelSize: 12
                    anchors.verticalCenter: parent.verticalCenter
                }
                Text {
                    text: "\u2715"
                    color: Theme.textMuted
                    font.pixelSize: 12
                    anchors.verticalCenter: parent.verticalCenter
                    MouseArea {
                        anchors.fill: parent
                        anchors.margins: -4
                        cursorShape: Qt.PointingHandCursor
                        onClicked: root.controlHintDismissed = true
                    }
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
