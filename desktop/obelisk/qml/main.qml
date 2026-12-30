import QtQuick
import QtQuick.Controls
import QtQuick.Window
import Obelisk

// Port of lib/screens/home_screen.dart. All chambers (Pairing Sigil,
// Screen, Calling, Notifications, File Manager) are wired up, with
// multi-tab support so multiple chambers can stay open side by side.
ApplicationWindow {
    id: window
    width: 1180
    height: 760
    minimumWidth: 760
    minimumHeight: 480
    visible: true
    title: "Obelisk"
    color: Theme.voidColor

    property bool navOpen: false
    property bool screenFullscreen: false
    property int preFullscreenVisibility: Window.Windowed
    // "pairing" | "screen" | "calling" | "notifications" | "files"
    property string activeChamber: "pairing"
    property var openTabs: []

    function enterScreenFullscreen() {
        if (window.activeChamber !== "screen")
            window.activeChamber = "screen";
        window.navOpen = false;
        window.preFullscreenVisibility = (window.visibility === Window.Maximized)
                                         ? Window.Maximized
                                         : Window.Windowed;
        window.screenFullscreen = true;
        window.showFullScreen();
    }

    function exitScreenFullscreen() {
        if (!window.screenFullscreen && window.visibility !== Window.FullScreen)
            return;
        window.screenFullscreen = false;
        if (window.preFullscreenVisibility === Window.Maximized) {
            window.showMaximized();
        } else {
            window.showNormal();
        }
    }

    function toggleScreenFullscreen() {
        if (window.screenFullscreen)
            window.exitScreenFullscreen();
        else
            window.enterScreenFullscreen();
    }

    onActiveChamberChanged: {
        if (window.activeChamber !== "screen" && window.screenFullscreen)
            window.exitScreenFullscreen();
    }

    onVisibilityChanged: function(vis) {
        if (window.screenFullscreen && vis !== Window.FullScreen)
            window.screenFullscreen = false;
    }

    Shortcut {
        sequence: "Escape"
        enabled: window.screenFullscreen
        onActivated: window.exitScreenFullscreen()
    }

    Shortcut {
        sequence: "F11"
        enabled: window.activeChamber === "screen"
        onActivated: window.toggleScreenFullscreen()
    }

    function chamberMeta(id) {
        switch (id) {
        case "screen":
            return { glyph: "\uD83D\uDCF1", label: "Screen" };
        case "calling":
            return { glyph: "\u260E", label: "Calling" };
        case "notifications":
            return { glyph: "\uD83D\uDD14", label: "Notifications" };
        case "files":
            return { glyph: "\uD83D\uDCC1", label: "File Manager" };
        case "clipboard":
            return { glyph: "\uD83D\uDCCB", label: "Clipboard" };
        default:
            return { glyph: "\u25A3", label: "Pairing Sigil" };
        }
    }

    function isTabOpen(id) {
        return window.openTabs.indexOf(id) !== -1;
    }

    function openChamber(id) {
        if (id === "pairing") {
            window.activeChamber = "pairing";
            return;
        }
        if (!window.isTabOpen(id)) {
            window.openTabs = window.openTabs.concat([id]);
        }
        window.activeChamber = id;
    }

    function closeChamber(id) {
        const idx = window.openTabs.indexOf(id);
        if (idx === -1) return;

        if (id === "screen" && screenTab.mirroring) {
            screenTab.toggle();
        }

        const next = window.openTabs.filter(function(t) { return t !== id; });
        window.openTabs = next;

        if (window.activeChamber === id) {
            if (next.length > 0) {
                window.activeChamber = next[Math.min(idx, next.length - 1)];
            } else {
                window.activeChamber = "pairing";
            }
        }
    }

    header: Rectangle {
        visible: !window.screenFullscreen
        height: visible ? 56 : 0
        color: Theme.abyss
        border.width: 0

        Rectangle {
            anchors.bottom: parent.bottom
            width: parent.width
            height: 1
            color: Qt.rgba(Theme.arcane.r, Theme.arcane.g, Theme.arcane.b, 0.25)
        }

        Row {
            anchors.verticalCenter: parent.verticalCenter
            anchors.left: parent.left
            anchors.leftMargin: 16
            spacing: 14

            Text {
                text: "Obelisk"
                color: Theme.goldBright
                font.family: Theme.displayFont
                font.pixelSize: 20
                font.weight: Font.DemiBold
            }

            Rectangle {
                visible: towerServer.deviceName.length > 0
                anchors.verticalCenter: parent.verticalCenter
                radius: 14
                color: Qt.rgba(Theme.success.r, Theme.success.g, Theme.success.b, 0.15)
                border.color: Qt.rgba(Theme.success.r, Theme.success.g, Theme.success.b, 0.4)
                border.width: 1
                width: deviceRow.implicitWidth + 24
                height: deviceRow.implicitHeight + 10

                Row {
                    id: deviceRow
                    anchors.centerIn: parent
                    spacing: 6
                    Text { text: "\uD83D\uDCF1"; font.pixelSize: 12; anchors.verticalCenter: parent.verticalCenter }
                    Text {
                        text: towerServer.deviceName
                        color: Theme.success
                        font.pixelSize: 12
                        font.weight: Font.DemiBold
                        anchors.verticalCenter: parent.verticalCenter
                    }
                }
            }
        }

        ToolButton {
            anchors.verticalCenter: parent.verticalCenter
            anchors.right: parent.right
            anchors.rightMargin: 12
            text: window.navOpen ? "\u2715" : "\u2630"
            onClicked: window.navOpen = !window.navOpen

            contentItem: Text {
                text: parent.text
                color: Theme.goldBright
                font.pixelSize: 18
                horizontalAlignment: Text.AlignHCenter
                verticalAlignment: Text.AlignVCenter
            }
            background: Item {}
        }
    }

    Rectangle {
        anchors.fill: parent
        gradient: Theme.backgroundGradient

        Row {
            anchors.fill: parent

            Column {
                width: parent.width - navPanel.width
                height: parent.height
                spacing: 0

                // --- Shared multi-tab strip -----------------------------
                Rectangle {
                    id: tabStrip
                    visible: !window.screenFullscreen && window.openTabs.length > 0
                    width: parent.width
                    height: visible ? 58 : 0
                    color: Theme.abyss

                    Rectangle {
                        anchors.bottom: parent.bottom
                        width: parent.width
                        height: 1
                        color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.5)
                    }

                    Rectangle {
                        id: pairingPill
                        anchors.left: parent.left
                        anchors.leftMargin: 12
                        anchors.verticalCenter: parent.verticalCenter
                        width: 38
                        height: 38
                        radius: 10
                        color: window.activeChamber === "pairing"
                               ? Theme.arcane
                               : (pairingMouse.containsMouse ? Theme.panelAlt : Theme.panel)
                        border.width: window.activeChamber === "pairing" ? 0 : 1
                        border.color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.6)

                        Text {
                            anchors.centerIn: parent
                            text: "\u25A3"
                            font.pixelSize: 15
                            color: window.activeChamber === "pairing" ? "white" : Theme.gold
                        }

                        MouseArea {
                            id: pairingMouse
                            anchors.fill: parent
                            hoverEnabled: true
                            cursorShape: Qt.PointingHandCursor
                            onClicked: window.activeChamber = "pairing"
                        }

                        ToolTip.visible: pairingMouse.containsMouse
                        ToolTip.text: "Pairing Sigil"
                        ToolTip.delay: 400
                    }

                    Rectangle {
                        id: stripDivider
                        anchors.left: pairingPill.right
                        anchors.leftMargin: 10
                        anchors.verticalCenter: parent.verticalCenter
                        width: 1
                        height: 24
                        color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.5)
                    }

                    Flickable {
                        anchors.left: stripDivider.right
                        anchors.leftMargin: 10
                        anchors.right: parent.right
                        anchors.rightMargin: 12
                        anchors.verticalCenter: parent.verticalCenter
                        height: 38
                        clip: true
                        contentWidth: tabsRow.implicitWidth
                        contentHeight: height
                        boundsBehavior: Flickable.StopAtBounds

                        Row {
                            id: tabsRow
                            spacing: 8
                            height: parent.height

                            Repeater {
                                model: window.openTabs

                                delegate: Rectangle {
                                    id: tabItem
                                    required property string modelData
                                    readonly property bool isActive: window.activeChamber === modelData
                                    readonly property var meta: window.chamberMeta(modelData)

                                    height: 38
                                    width: tabRow.implicitWidth + 24
                                    radius: 10
                                    color: isActive
                                           ? Theme.arcane
                                           : (tabMouse.containsMouse || closeMouse.containsMouse
                                              ? Theme.panelAlt
                                              : Theme.panel)
                                    border.width: isActive ? 0 : 1
                                    border.color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.6)

                                    MouseArea {
                                        id: tabMouse
                                        anchors.fill: parent
                                        acceptedButtons: Qt.LeftButton | Qt.MiddleButton
                                        hoverEnabled: true
                                        cursorShape: Qt.PointingHandCursor
                                        onClicked: function(mouse) {
                                            if (mouse.button === Qt.MiddleButton) {
                                                window.closeChamber(tabItem.modelData);
                                            } else {
                                                window.activeChamber = tabItem.modelData;
                                            }
                                        }
                                    }

                                    Row {
                                        id: tabRow
                                        anchors.centerIn: parent
                                        spacing: 8

                                        Text {
                                            text: tabItem.meta.glyph
                                            font.pixelSize: 14
                                            color: tabItem.isActive ? "white" : Theme.gold
                                            anchors.verticalCenter: parent.verticalCenter
                                        }

                                        Text {
                                            text: tabItem.meta.label
                                            color: tabItem.isActive ? "white" : Theme.textPrimary
                                            font.weight: tabItem.isActive ? Font.DemiBold : Font.Normal
                                            font.family: Theme.bodyFont
                                            font.pixelSize: 14
                                            anchors.verticalCenter: parent.verticalCenter
                                        }

                                        Rectangle {
                                            width: 20
                                            height: 20
                                            radius: 6
                                            anchors.verticalCenter: parent.verticalCenter
                                            color: closeMouse.containsMouse
                                                   ? (tabItem.isActive
                                                      ? Qt.rgba(1, 1, 1, 0.2)
                                                      : Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.25))
                                                   : "transparent"

                                            Text {
                                                anchors.centerIn: parent
                                                text: "\u2715"
                                                color: tabItem.isActive
                                                       ? "white"
                                                       : (closeMouse.containsMouse ? Theme.textPrimary : Theme.textMuted)
                                                font.pixelSize: 11
                                            }

                                            MouseArea {
                                                id: closeMouse
                                                anchors.fill: parent
                                                hoverEnabled: true
                                                cursorShape: Qt.PointingHandCursor
                                                onClicked: window.closeChamber(tabItem.modelData)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // --- Chamber stack --------------------------------------
                Item {
                    width: parent.width
                    height: parent.height - tabStrip.height

                    QrPanel {
                        anchors.fill: parent
                        visible: window.activeChamber === "pairing"
                        onChamberRequested: function(chamberId) {
                            window.openChamber(chamberId);
                        }
                    }

                    ScreenTab {
                        id: screenTab
                        width: parent.width
                        height: parent.height
                        visible: window.activeChamber === "screen"
                        fullscreenMode: window.screenFullscreen
                        onToggleFullscreenRequested: window.toggleScreenFullscreen()
                        onExitFullscreenRequested: window.exitScreenFullscreen()
                    }

                    CallingTab {
                        width: parent.width
                        height: parent.height
                        visible: window.activeChamber === "calling"
                    }

                    NotificationsTab {
                        width: parent.width
                        height: parent.height
                        visible: window.activeChamber === "notifications"
                    }

                    FileManagerTab {
                        width: parent.width
                        height: parent.height
                        visible: window.activeChamber === "files"
                    }

                    ClipboardTab {
                        width: parent.width
                        height: parent.height
                        visible: window.activeChamber === "clipboard"
                    }
                }
            }

            // --- Nav panel ("Chambers") ---------------------------------
            Rectangle {
                id: navPanel
                width: (!window.screenFullscreen && window.navOpen) ? 250 : 0
                height: parent.height
                color: Theme.abyss
                clip: true

                Behavior on width { NumberAnimation { duration: 220; easing.type: Easing.OutCubic } }

                Rectangle {
                    anchors.left: parent.left
                    width: 1
                    height: parent.height
                    color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.5)
                }

                Column {
                    width: parent.width
                    anchors.top: parent.top
                    anchors.topMargin: 16
                    spacing: 3

                    Text {
                        anchors.left: parent.left
                        anchors.leftMargin: 20
                        text: "CHAMBERS"
                        color: Theme.textMuted
                        font.letterSpacing: 2.5
                        font.pixelSize: 11
                    }

                    Item { width: 1; height: 8 }

                    NavButton {
                        width: navPanel.width
                        glyph: "\uD83D\uDCF1"
                        label: "Screen"
                        active: window.activeChamber === "screen"
                        open: window.isTabOpen("screen")
                        onClicked: window.openChamber("screen")
                    }
                    NavButton {
                        width: navPanel.width
                        glyph: "\u260E"
                        label: "Calling"
                        active: window.activeChamber === "calling"
                        open: window.isTabOpen("calling")
                        onClicked: window.openChamber("calling")
                    }
                    NavButton {
                        width: navPanel.width
                        glyph: "\uD83D\uDD14"
                        label: "Notifications"
                        active: window.activeChamber === "notifications"
                        open: window.isTabOpen("notifications")
                        onClicked: window.openChamber("notifications")
                    }
                    NavButton {
                        width: navPanel.width
                        glyph: "\uD83D\uDCC1"
                        label: "File Manager"
                        active: window.activeChamber === "files"
                        open: window.isTabOpen("files")
                        onClicked: window.openChamber("files")
                    }
                    NavButton {
                        width: navPanel.width
                        glyph: "\uD83D\uDCCB"
                        label: "Clipboard"
                        active: window.activeChamber === "clipboard"
                        open: window.isTabOpen("clipboard")
                        onClicked: window.openChamber("clipboard")
                    }

                    Item { width: 1; height: 16 }
                    Rectangle {
                        anchors.left: parent.left
                        anchors.leftMargin: 20
                        anchors.right: parent.right
                        anchors.rightMargin: 20
                        height: 1
                        color: Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.5)
                    }
                    Item { width: 1; height: 16 }

                    NavButton {
                        width: navPanel.width
                        glyph: "\u25A3"
                        label: "Pairing Sigil"
                        active: window.activeChamber === "pairing"
                        onClicked: window.openChamber("pairing")
                    }
                }
            }
        }

        // --- Global floating transfer progress / completion card -------
        Rectangle {
            id: transferCard
            z: 20
            visible: fileManager.transferActive || fileManager.transferToastText.length > 0
            width: 360
            height: fileManager.transferActive ? activeCol.implicitHeight + 28 : toastRow.implicitHeight + 24
            anchors.right: parent.right
            anchors.bottom: parent.bottom
            anchors.margins: 20
            radius: 14
            color: Theme.abyss
            border.width: 1.2
            border.color: fileManager.transferActive
                          ? (fileManager.transferOutgoing ? Theme.gold : Theme.arcaneBright)
                          : Theme.success

            // Active progress view
            Column {
                id: activeCol
                visible: fileManager.transferActive
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                anchors.margins: 14
                spacing: 8

                Row {
                    width: parent.width
                    spacing: 8

                    Text {
                        text: fileManager.transferOutgoing ? "\u2B06" : "\u2B07"
                        color: fileManager.transferOutgoing ? Theme.goldBright : Theme.arcaneBright
                        font.pixelSize: 13
                        anchors.verticalCenter: parent.verticalCenter
                    }

                    Text {
                        width: parent.width - 24 - transferMetaText.implicitWidth - 16
                        text: (fileManager.transferOutgoing ? "Sending" : "Receiving")
                              + (fileManager.transferTotal > 1 ? " " + fileManager.transferIndex + "/" + fileManager.transferTotal : "")
                              + " \u00B7 " + fileManager.transferFileName
                        color: Theme.textPrimary
                        font.family: Theme.bodyFont
                        font.pixelSize: 12
                        font.weight: Font.DemiBold
                        elide: Text.ElideMiddle
                        anchors.verticalCenter: parent.verticalCenter
                    }

                    Text {
                        id: transferMetaText
                        horizontalAlignment: Text.AlignRight
                        text: {
                            var pct = fileManager.transferProgress >= 0
                                      ? Math.round(Math.max(0, Math.min(1, fileManager.transferProgress)) * 100) + "%"
                                      : "\u2026";
                            return fileManager.transferSpeedText.length > 0
                                   ? fileManager.transferSpeedText + " \u00B7 " + pct
                                   : pct;
                        }
                        color: Theme.goldBright
                        font.family: "monospace"
                        font.pixelSize: 11
                        font.bold: true
                        anchors.verticalCenter: parent.verticalCenter
                    }
                }

                Rectangle {
                    width: parent.width
                    height: 6
                    radius: 3
                    color: Theme.panelBorder
                    clip: true

                    Rectangle {
                        height: parent.height
                        radius: 3
                        width: fileManager.transferProgress >= 0
                               ? Math.max(6, parent.width * Math.max(0, Math.min(1, fileManager.transferProgress)))
                               : parent.width * 0.35
                        color: fileManager.transferOutgoing ? Theme.goldBright : Theme.arcaneBright
                        Behavior on width { NumberAnimation { duration: 100 } }
                    }
                }
            }

            // Completion toast view
            Row {
                id: toastRow
                visible: !fileManager.transferActive && fileManager.transferToastText.length > 0
                anchors.left: parent.left
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                anchors.margins: 14
                spacing: 10

                Text {
                    text: "\u2713"
                    color: Theme.success
                    font.pixelSize: 15
                    font.bold: true
                    anchors.verticalCenter: parent.verticalCenter
                }

                Column {
                    width: parent.width - 54
                    spacing: 6
                    anchors.verticalCenter: parent.verticalCenter

                    Text {
                        width: parent.width
                        text: fileManager.transferToastText
                        color: Theme.textPrimary
                        font.family: Theme.bodyFont
                        font.pixelSize: 12
                        wrapMode: Text.WordWrap
                    }

                    Text {
                        visible: fileManager.transferToastCanOpenDownloads
                        text: "Open Downloads"
                        color: Theme.goldBright
                        font.family: Theme.bodyFont
                        font.pixelSize: 11
                        font.weight: Font.DemiBold
                        MouseArea {
                            anchors.fill: parent
                            anchors.margins: -4
                            cursorShape: Qt.PointingHandCursor
                            onClicked: {
                                fileManager.openDownloadsFolder();
                                fileManager.dismissTransferToast();
                            }
                        }
                    }
                }

                Text {
                    text: "\u2715"
                    color: Theme.textMuted
                    font.pixelSize: 12
                    anchors.top: parent.top
                    MouseArea {
                        anchors.fill: parent
                        anchors.margins: -6
                        cursorShape: Qt.PointingHandCursor
                        onClicked: fileManager.dismissTransferToast()
                    }
                }
            }
        }
    }

    component NavButton: Rectangle {
        id: navBtn
        property string glyph: ""
        property string label: ""
        property bool active: false
        property bool open: false
        property bool enabled: true
        signal clicked()

        height: 54
        color: active ? Theme.panel : "transparent"
        radius: 10

        Row {
            anchors.verticalCenter: parent.verticalCenter
            anchors.left: parent.left
            anchors.leftMargin: 10
            spacing: 12
            opacity: navBtn.enabled ? 1.0 : 0.4

            Rectangle {
                width: 34; height: 34; radius: 9
                color: navBtn.active ? Theme.arcane : Theme.panelAlt
                Text {
                    anchors.centerIn: parent
                    text: navBtn.glyph
                    font.pixelSize: 15
                    color: navBtn.active ? "white" : Theme.gold
                }
            }

            Text {
                text: navBtn.label
                color: navBtn.active ? Theme.goldBright : Theme.textPrimary
                font.weight: navBtn.active ? Font.DemiBold : Font.Normal
                font.family: Theme.bodyFont
                anchors.verticalCenter: parent.verticalCenter
            }
        }

        Rectangle {
            visible: navBtn.open && !navBtn.active
            anchors.right: parent.right
            anchors.rightMargin: 16
            anchors.verticalCenter: parent.verticalCenter
            width: 6
            height: 6
            radius: 3
            color: Theme.gold
        }

        MouseArea {
            anchors.fill: parent
            enabled: navBtn.enabled
            cursorShape: navBtn.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
            onClicked: navBtn.clicked()
        }
    }

    // --- Missing notification backend popup -----------------------------
    Popup {
        id: notifBackendPopup
        modal: true
        anchors.centerIn: Overlay.overlay
        width: Math.min(window.width - 64, 480)
        padding: 24
        closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside

        background: Rectangle {
            radius: 18
            color: Theme.abyss
            border.width: 1.2
            border.color: Theme.panelBorder
        }

        Column {
            width: parent.width
            spacing: 14

            Row {
                spacing: 10
                width: parent.width
                Text {
                    text: "\uD83D\uDD14"
                    font.pixelSize: 20
                    anchors.verticalCenter: parent.verticalCenter
                }
                Text {
                    text: desktopNotifier.missingBackendTitle
                    color: Theme.goldBright
                    font.family: Theme.bodyFont
                    font.pixelSize: 16
                    font.bold: true
                    wrapMode: Text.WordWrap
                    width: parent.width - 32
                    anchors.verticalCenter: parent.verticalCenter
                }
            }

            Text {
                width: parent.width
                text: desktopNotifier.missingBackendMessage
                color: Theme.textPrimary
                font.family: Theme.bodyFont
                font.pixelSize: 13
                wrapMode: Text.WordWrap
            }

            Rectangle {
                visible: desktopNotifier.installCommand.length > 0
                width: parent.width
                height: cmdText.implicitHeight + 20
                radius: 10
                color: Theme.voidColor
                border.width: 1
                border.color: Theme.panelBorder

                Text {
                    id: cmdText
                    anchors.fill: parent
                    anchors.margins: 10
                    text: desktopNotifier.installCommand
                    color: Theme.gold
                    font.family: "monospace"
                    font.pixelSize: 12
                    wrapMode: Text.WrapAnywhere
                }
            }

            Text {
                visible: desktopNotifier.installStatus.length > 0
                width: parent.width
                text: desktopNotifier.installStatus
                color: desktopNotifier.installing ? Theme.goldBright : Theme.textMuted
                font.family: Theme.bodyFont
                font.pixelSize: 12
                font.italic: true
                wrapMode: Text.WordWrap
            }

            Row {
                anchors.right: parent.right
                spacing: 10

                Button {
                    text: "Dismiss"
                    onClicked: notifBackendPopup.close()
                    background: Rectangle {
                        radius: 10
                        color: "transparent"
                        border.width: 1
                        border.color: Theme.panelBorder
                    }
                    contentItem: Text {
                        text: parent.text
                        color: Theme.textMuted
                        font.family: Theme.bodyFont
                        font.pixelSize: 13
                        horizontalAlignment: Text.AlignHCenter
                        verticalAlignment: Text.AlignVCenter
                        leftPadding: 14; rightPadding: 14
                    }
                }

                Button {
                    text: "Re-check"
                    onClicked: desktopNotifier.recheckBackend()
                    background: Rectangle {
                        radius: 10
                        color: Theme.panelAlt
                        border.width: 1
                        border.color: Theme.panelBorder
                    }
                    contentItem: Text {
                        text: parent.text
                        color: Theme.textPrimary
                        font.family: Theme.bodyFont
                        font.pixelSize: 13
                        horizontalAlignment: Text.AlignHCenter
                        verticalAlignment: Text.AlignVCenter
                        leftPadding: 14; rightPadding: 14
                    }
                }

                Button {
                    visible: desktopNotifier.canAutoInstall
                    enabled: !desktopNotifier.installing
                    text: desktopNotifier.installing ? "Installing\u2026" : desktopNotifier.installActionLabel
                    onClicked: desktopNotifier.installMissingBackend()
                    background: Rectangle {
                        radius: 10
                        color: parent.enabled ? Theme.arcane : Theme.panel
                    }
                    contentItem: Text {
                        text: parent.text
                        color: "white"
                        font.family: Theme.bodyFont
                        font.pixelSize: 13
                        font.weight: Font.DemiBold
                        horizontalAlignment: Text.AlignHCenter
                        verticalAlignment: Text.AlignVCenter
                        leftPadding: 16; rightPadding: 16
                    }
                }
            }
        }
    }

    Connections {
        target: desktopNotifier
        function onBackendStateChanged() {
            if (desktopNotifier.notificationBackendAvailable)
                notifBackendPopup.close();
        }
    }

    Component.onCompleted: {
        if (!desktopNotifier.notificationBackendAvailable)
            notifBackendPopup.open();
    }
}
