import QtQuick
import QtQuick.Controls
import Obelisk

// Pairing sigil panel that morphs into a live "Bound Sanctuary" portal
// when a phone connects: 20s arcane countdown ring + rotation flash
// while unbound, orbiting portal + telemetry + 1-click chamber cards
// + Sever button while bound. Built strictly on Qt 6.4+ primitives.
Rectangle {
    id: root
    gradient: Theme.backgroundGradient

    signal chamberRequested(string chamberId)

    readonly property var fantasyLines: [
        "\u201cSpeak the sigil aloud to your phone, and the obelisk shall answer.\u201d",
        "\u201cTwo vessels, one will. Scan to bind them.\u201d",
        "\u201cThe scroll awaits a sigil to bind it to the far obelisk.\u201d",
        "\u201cNo sigil lasts forever \u2014 a new one blooms should this one fade.\u201d",
        "\u201cThrough ether and copper, the far-seeing begins.\u201d"
    ]
    property string currentLine: fantasyLines[Math.floor(Math.random() * fantasyLines.length)]
    property real lineOpacity: 1.0

    property real glowPhase: 0.0
    property real portalPhase: 0.0
    property real tokenRemaining: 1.0
    property real flashOpacity: 0.0
    property int connectedSeconds: 0

    readonly property int secondsLeft: Math.max(0, Math.ceil(tokenRemaining * 20))

    function formatDuration(sec) {
        const h = Math.floor(sec / 3600);
        const m = Math.floor((sec % 3600) / 60);
        const s = sec % 60;
        const pad = function(n) { return n < 10 ? "0" + n : "" + n; };
        return h > 0 ? pad(h) + ":" + pad(m) + ":" + pad(s) : pad(m) + ":" + pad(s);
    }

    function restartTokenCountdown() {
        countdownAnim.stop();
        root.tokenRemaining = 1.0;
        if (!towerServer.isBound && towerServer.qrPayload.length > 0) {
            countdownAnim.start();
        }
    }

    onTokenRemainingChanged: countdownCanvas.requestPaint()
    onFlashOpacityChanged: countdownCanvas.requestPaint()
    onPortalPhaseChanged: if (portalCanvas.visible) portalCanvas.requestPaint()

    NumberAnimation {
        id: countdownAnim
        target: root
        property: "tokenRemaining"
        from: 1.0
        to: 0.0
        duration: 20000
        easing.type: Easing.Linear
    }

    SequentialAnimation {
        id: flashAnim
        NumberAnimation { target: root; property: "flashOpacity"; from: 0.0; to: 1.0; duration: 140; easing.type: Easing.OutQuad }
        NumberAnimation { target: root; property: "flashOpacity"; from: 1.0; to: 0.0; duration: 520; easing.type: Easing.OutCubic }
    }

    SequentialAnimation {
        id: quoteSwapAnim
        NumberAnimation { target: root; property: "lineOpacity"; to: 0.0; duration: 180; easing.type: Easing.OutQuad }
        ScriptAction {
            script: {
                const next = root.fantasyLines[Math.floor(Math.random() * root.fantasyLines.length)];
                root.currentLine = next;
            }
        }
        NumberAnimation { target: root; property: "lineOpacity"; to: 1.0; duration: 280; easing.type: Easing.InQuad }
    }

    SequentialAnimation on glowPhase {
        running: root.visible && !towerServer.isBound
        loops: Animation.Infinite
        NumberAnimation { from: 0.0; to: 1.0; duration: 3000; easing.type: Easing.InOutSine }
        NumberAnimation { from: 1.0; to: 0.0; duration: 3000; easing.type: Easing.InOutSine }
    }

    NumberAnimation on portalPhase {
        running: root.visible && towerServer.isBound
        loops: Animation.Infinite
        from: 0.0
        to: 1.0
        duration: 12000
        easing.type: Easing.Linear
    }

    Timer {
        interval: 1000
        repeat: true
        running: towerServer.isBound
        onTriggered: root.connectedSeconds += 1
    }

    Connections {
        target: towerServer
        function onQrPayloadChanged() {
            if (!towerServer.isBound) {
                root.restartTokenCountdown();
                flashAnim.restart();
                quoteSwapAnim.restart();
            }
        }
        function onStatusChanged() {
            if (towerServer.isBound) {
                countdownAnim.stop();
                root.connectedSeconds = 0;
            } else {
                root.restartTokenCountdown();
            }
        }
    }

    Component.onCompleted: {
        if (!towerServer.isBound && towerServer.qrPayload.length > 0) {
            root.restartTokenCountdown();
        }
    }

    // --- UNBOUND VIEW (Rotating Sigil + 20s countdown ring) -------------
    Item {
        id: unboundView
        anchors.fill: parent
        opacity: towerServer.isBound ? 0.0 : 1.0
        scale: towerServer.isBound ? 0.94 : 1.0
        visible: opacity > 0.01

        Behavior on opacity { NumberAnimation { duration: 280; easing.type: Easing.OutCubic } }
        Behavior on scale { NumberAnimation { duration: 280; easing.type: Easing.OutCubic } }

        Column {
            anchors.centerIn: parent
            spacing: 0
            width: Math.min(root.width - 80, 480)

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: "Obelisk"
                font.family: Theme.displayFont
                font.pixelSize: 46
                font.weight: Font.DemiBold
                font.letterSpacing: 1.2
                color: Theme.goldBright
            }

            Item { width: 1; height: 6 }

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: "the obelisk awaits a bearer of the sigil"
                font.family: Theme.bodyFont
                font.italic: true
                font.pixelSize: 13
                color: Theme.textMuted
            }

            Item { width: 1; height: 28 }

            Item {
                anchors.horizontalCenter: parent.horizontalCenter
                width: 304
                height: 304

                // Soft pulsing concentric glow behind card (Qt 6.4 safe)
                Repeater {
                    model: 3
                    Rectangle {
                        readonly property real growth: (index + 1) * (6 + root.glowPhase * 8)
                        anchors.centerIn: parent
                        width: 284 + growth * 2
                        height: 284 + growth * 2
                        radius: 22 + growth
                        color: "transparent"
                        border.width: growth
                        border.color: Qt.rgba(Theme.arcane.r, Theme.arcane.g, Theme.arcane.b,
                                               (0.14 - index * 0.04) * (0.6 + root.glowPhase * 0.6))
                    }
                }

                // 20-second rounded-rect countdown ring + rotation flash
                Canvas {
                    id: countdownCanvas
                    anchors.fill: parent
                    onPaint: {
                        const ctx = getContext("2d");
                        ctx.clearRect(0, 0, width, height);

                        const pad = 4;
                        const x = pad;
                        const y = pad;
                        const w = width - pad * 2;
                        const h = height - pad * 2;
                        const r = 24;

                        // Helper to trace rounded rect starting at top-center clockwise
                        function tracePath(ctx) {
                            ctx.beginPath();
                            ctx.moveTo(x + w / 2, y);
                            ctx.lineTo(x + w - r, y);
                            ctx.arcTo(x + w, y, x + w, y + r, r);
                            ctx.lineTo(x + w, y + h - r);
                            ctx.arcTo(x + w, y + h, x + w - r, y + h, r);
                            ctx.lineTo(x + r, y + h);
                            ctx.arcTo(x, y + h, x, y + h - r, r);
                            ctx.lineTo(x, y + r);
                            ctx.arcTo(x, y, x + r, y, r);
                            ctx.closePath();
                        }

                        // Subtle track border
                        tracePath(ctx);
                        ctx.strokeStyle = "rgba(58, 47, 92, 0.55)";
                        ctx.lineWidth = 3;
                        ctx.stroke();

                        // Remaining countdown stroke using dash trick
                        const straight = 2 * (w - 2 * r) + 2 * (h - 2 * r);
                        const corners = 2 * Math.PI * r;
                        const totalLen = straight + corners;
                        const rem = Math.max(0, Math.min(1, root.tokenRemaining));
                        const dashLen = totalLen * rem;

                        tracePath(ctx);
                        ctx.setLineDash([dashLen, totalLen]);
                        ctx.lineCap = "round";
                        ctx.lineWidth = 3.5;

                        if (root.flashOpacity > 0.05) {
                            ctx.strokeStyle = "rgba(242, 208, 107, " + (0.6 + root.flashOpacity * 0.4) + ")";
                        } else if (rem < 0.22) {
                            ctx.strokeStyle = "#E2703A";
                        } else {
                            ctx.strokeStyle = "#D4AF37";
                        }
                        ctx.stroke();
                        ctx.setLineDash([]);
                    }
                }

                Rectangle {
                    id: qrCard
                    anchors.centerIn: parent
                    width: 280
                    height: 280
                    radius: 20
                    color: "white"
                    border.color: root.flashOpacity > 0.05
                                  ? Qt.rgba(Theme.goldBright.r, Theme.goldBright.g, Theme.goldBright.b, 0.6 + root.flashOpacity * 0.4)
                                  : Qt.rgba(Theme.arcaneBright.r, Theme.arcaneBright.g, Theme.arcaneBright.b, 0.55)
                    border.width: root.flashOpacity > 0.05 ? 2.5 : 1.5
                }

                QrCodeItem {
                    anchors.centerIn: parent
                    width: 238
                    height: 238
                    text: towerServer.qrPayload
                    moduleColor: Theme.voidColor
                    backgroundColor: "white"
                    visible: towerServer.qrPayload.length > 0
                }

                Rectangle {
                    anchors.centerIn: parent
                    width: 280
                    height: 280
                    radius: 20
                    color: Qt.rgba(Theme.goldBright.r, Theme.goldBright.g, Theme.goldBright.b, root.flashOpacity * 0.28)
                    visible: root.flashOpacity > 0.01
                }

                BusyIndicator {
                    anchors.centerIn: parent
                    running: towerServer.qrPayload.length === 0
                    visible: running
                }
            }

            Item { width: 1; height: 24 }

            Rectangle {
                id: statusChip
                anchors.horizontalCenter: parent.horizontalCenter
                radius: 24
                height: statusRow.implicitHeight + 18
                width: statusRow.implicitWidth + 32

                readonly property color chipColor: towerServer.status === TowerServer.Disconnected
                                                   ? Theme.blood
                                                   : (root.secondsLeft <= 4 ? Theme.ember : Theme.gold)
                readonly property string chipLabel: towerServer.status === TowerServer.Disconnected
                                                    ? "The link was severed"
                                                    : "Awaiting a bearer of the sigil"

                color: Qt.rgba(chipColor.r, chipColor.g, chipColor.b, 0.13)
                border.color: Qt.rgba(chipColor.r, chipColor.g, chipColor.b, 0.5)
                border.width: 1

                Row {
                    id: statusRow
                    anchors.centerIn: parent
                    spacing: 8

                    Rectangle {
                        width: 8; height: 8; radius: 4
                        anchors.verticalCenter: parent.verticalCenter
                        color: statusChip.chipColor
                    }

                    Text {
                        text: statusChip.chipLabel
                        color: statusChip.chipColor
                        font.family: Theme.bodyFont
                        font.pixelSize: 13
                        font.weight: Font.DemiBold
                        anchors.verticalCenter: parent.verticalCenter
                    }

                    Text {
                        visible: towerServer.qrPayload.length > 0
                        text: "\u2022 " + root.secondsLeft + "s"
                        color: Qt.rgba(statusChip.chipColor.r, statusChip.chipColor.g, statusChip.chipColor.b, 0.85)
                        font.family: "monospace"
                        font.pixelSize: 12
                        font.weight: Font.DemiBold
                        anchors.verticalCenter: parent.verticalCenter
                    }
                }
            }

            Item { width: 1; height: 18 }

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                width: parent.width - 100
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.WordWrap
                text: root.currentLine
                opacity: root.lineOpacity
                font.family: Theme.bodyFont
                font.italic: true
                font.pixelSize: 14
                color: Theme.textMuted
            }

            Item { width: 1; height: towerServer.hasTrustedDevice ? 16 : 0 }

            Rectangle {
                visible: towerServer.hasTrustedDevice
                anchors.horizontalCenter: parent.horizontalCenter
                radius: 16
                height: 32
                width: trustedRow.implicitWidth + 24
                color: Theme.panel
                border.color: Theme.panelBorder
                border.width: 1

                Row {
                    id: trustedRow
                    anchors.centerIn: parent
                    spacing: 10

                    Text {
                        text: "Trusted: " + (towerServer.trustedDevice.length > 0 ? towerServer.trustedDevice : "Phone") + " \u00B7 1-tap rebind ready"
                        color: Theme.textMuted
                        font.family: Theme.bodyFont
                        font.pixelSize: 12
                        anchors.verticalCenter: parent.verticalCenter
                    }

                    Text {
                        text: "Forget"
                        color: forgetUnboundMouse.containsMouse ? Theme.blood : Theme.goldBright
                        font.family: Theme.bodyFont
                        font.pixelSize: 12
                        font.weight: Font.DemiBold
                        anchors.verticalCenter: parent.verticalCenter

                        MouseArea {
                            id: forgetUnboundMouse
                            anchors.fill: parent
                            anchors.margins: -6
                            hoverEnabled: true
                            cursorShape: Qt.PointingHandCursor
                            onClicked: towerServer.forgetTrustedDevice()
                        }
                    }
                }
            }
        }
    }

    // --- BOUND SANCTUARY VIEW (Orbiting Portal + Quick-Launch Chambers) -
    Item {
        id: boundView
        anchors.fill: parent
        opacity: towerServer.isBound ? 1.0 : 0.0
        scale: towerServer.isBound ? 1.0 : 1.04
        visible: opacity > 0.01

        Behavior on opacity { NumberAnimation { duration: 320; easing.type: Easing.OutCubic } }
        Behavior on scale { NumberAnimation { duration: 320; easing.type: Easing.OutCubic } }

        Column {
            anchors.centerIn: parent
            spacing: 0
            width: Math.min(root.width - 48, 900)

            // Orbiting portal emblem
            Item {
                anchors.horizontalCenter: parent.horizontalCenter
                width: 184
                height: 184

                Canvas {
                    id: portalCanvas
                    anchors.fill: parent
                    onPaint: {
                        const ctx = getContext("2d");
                        ctx.clearRect(0, 0, width, height);

                        const cx = width / 2;
                        const cy = height / 2;
                        const p = root.portalPhase;
                        const breathe = 0.5 + 0.5 * Math.sin(p * Math.PI * 4);

                        // Breathing emerald-gold halo
                        const grad = ctx.createRadialGradient(cx, cy, 18, cx, cy, 88);
                        grad.addColorStop(0.0, "rgba(79, 166, 120, " + (0.30 + breathe * 0.16) + ")");
                        grad.addColorStop(0.55, "rgba(123, 92, 250, " + (0.14 + breathe * 0.08) + ")");
                        grad.addColorStop(1.0, "rgba(10, 9, 18, 0)");
                        ctx.fillStyle = grad;
                        ctx.beginPath();
                        ctx.arc(cx, cy, 88, 0, Math.PI * 2);
                        ctx.fill();

                        // Outer dashed rune ring (clockwise)
                        ctx.save();
                        ctx.translate(cx, cy);
                        ctx.rotate(p * Math.PI * 2);
                        ctx.setLineDash([7, 7]);
                        ctx.strokeStyle = "rgba(79, 166, 120, 0.72)";
                        ctx.lineWidth = 1.6;
                        ctx.beginPath();
                        ctx.arc(0, 0, 74, 0, Math.PI * 2);
                        ctx.stroke();
                        ctx.setLineDash([]);

                        // 8 gold nodes around outer ring
                        ctx.fillStyle = "rgba(242, 208, 107, 0.85)";
                        for (let i = 0; i < 8; i++) {
                            const a = i * (Math.PI / 4);
                            const r = (i % 2 === 0) ? 3.2 : 2.0;
                            ctx.beginPath();
                            ctx.arc(Math.cos(a) * 74, Math.sin(a) * 74, r, 0, Math.PI * 2);
                            ctx.fill();
                        }
                        ctx.restore();

                        // Inner counter-rotating arcane-gold arcs
                        ctx.save();
                        ctx.translate(cx, cy);
                        ctx.rotate(-p * Math.PI * 4);
                        ctx.lineCap = "round";
                        ctx.lineWidth = 2.6;
                        ctx.strokeStyle = "rgba(212, 175, 55, 0.88)";
                        for (let j = 0; j < 3; j++) {
                            const start = j * (Math.PI * 2 / 3);
                            const end = start + 1.0;
                            ctx.beginPath();
                            ctx.arc(0, 0, 56, start, end);
                            ctx.stroke();
                            ctx.fillStyle = "#F2D06B";
                            ctx.beginPath();
                            ctx.arc(Math.cos(end) * 56, Math.sin(end) * 56, 3.0, 0, Math.PI * 2);
                            ctx.fill();
                        }
                        ctx.restore();

                        // Floating sparks
                        for (let k = 0; k < 6; k++) {
                            const sp = (p * 2 + k * 0.17) % 1.0;
                            const ang = k * 1.05 + Math.sin(p * Math.PI * 2 + k) * 0.25;
                            const dist = 42 + sp * 42;
                            const sx = cx + Math.cos(ang) * dist;
                            const sy = cy + Math.sin(ang) * dist - sp * 10;
                            const sa = Math.sin(sp * Math.PI) * 0.8;
                            ctx.fillStyle = k % 2 === 0
                                            ? "rgba(242, 208, 107, " + sa + ")"
                                            : "rgba(79, 166, 120, " + sa + ")";
                            ctx.beginPath();
                            ctx.arc(sx, sy, 2.2, 0, Math.PI * 2);
                            ctx.fill();
                        }

                        // Core dark medallion
                        ctx.fillStyle = "#14121F";
                        ctx.beginPath();
                        ctx.arc(cx, cy, 40, 0, Math.PI * 2);
                        ctx.fill();
                        ctx.strokeStyle = "rgba(79, 166, 120, 0.9)";
                        ctx.lineWidth = 2;
                        ctx.stroke();
                    }
                }

                Text {
                    anchors.centerIn: parent
                    text: "\uD83D\uDCF1"
                    font.pixelSize: 28
                }
            }

            Item { width: 1; height: 14 }

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: "Bound to " + (towerServer.deviceName.length > 0 ? towerServer.deviceName : "your phone")
                font.family: Theme.displayFont
                font.pixelSize: 30
                font.weight: Font.DemiBold
                font.letterSpacing: 0.6
                color: Theme.goldBright
                horizontalAlignment: Text.AlignHCenter
                elide: Text.ElideRight
                width: parent.width
            }

            Item { width: 1; height: 10 }

            // Telemetry chip row
            Row {
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: 10

                Rectangle {
                    radius: 16
                    height: 30
                    width: connChipRow.implicitWidth + 24
                    color: Qt.rgba(Theme.success.r, Theme.success.g, Theme.success.b, 0.14)
                    border.color: Qt.rgba(Theme.success.r, Theme.success.g, Theme.success.b, 0.5)
                    border.width: 1

                    Row {
                        id: connChipRow
                        anchors.centerIn: parent
                        spacing: 6
                        Rectangle {
                            width: 7; height: 7; radius: 3.5
                            color: Theme.success
                            anchors.verticalCenter: parent.verticalCenter
                            opacity: 0.65 + 0.35 * Math.sin(root.portalPhase * Math.PI * 8)
                        }
                        Text {
                            text: "Connected"
                            color: Theme.success
                            font.family: Theme.bodyFont
                            font.pixelSize: 12
                            font.weight: Font.DemiBold
                            anchors.verticalCenter: parent.verticalCenter
                        }
                    }
                }

                Rectangle {
                    radius: 16
                    height: 30
                    width: addrText.implicitWidth + 24
                    color: Theme.panel
                    border.color: Theme.panelBorder
                    border.width: 1

                    Text {
                        id: addrText
                        anchors.centerIn: parent
                        text: (towerServer.localIp.length > 0 ? towerServer.localIp : "LAN") + ":53211"
                        color: Theme.textPrimary
                        font.family: "monospace"
                        font.pixelSize: 12
                    }
                }

                Rectangle {
                    radius: 16
                    height: 30
                    width: uptimeText.implicitWidth + 24
                    color: Theme.panel
                    border.color: Theme.panelBorder
                    border.width: 1

                    Text {
                        id: uptimeText
                        anchors.centerIn: parent
                        text: root.formatDuration(root.connectedSeconds)
                        color: Theme.goldBright
                        font.family: "monospace"
                        font.pixelSize: 12
                    }
                }
            }

            Item { width: 1; height: 28 }

            // 5 Quick-Launch Chamber Cards
            Grid {
                id: chamberGrid
                anchors.horizontalCenter: parent.horizontalCenter
                columns: root.width >= 900 ? 5 : (root.width >= 600 ? 3 : 2)
                columnSpacing: 14
                rowSpacing: 14

                QuickChamberCard {
                    chamberId: "screen"
                    glyph: "\uD83D\uDCF1"
                    title: "Screen"
                    subtitle: "Mirror live display"
                    accent: Theme.arcaneBright
                }
                QuickChamberCard {
                    chamberId: "calling"
                    glyph: "\u260E"
                    title: "Calling"
                    subtitle: "Incoming call monitor"
                    accent: Theme.success
                }
                QuickChamberCard {
                    chamberId: "notifications"
                    glyph: "\uD83D\uDD14"
                    title: "Notifications"
                    subtitle: "Live whisper feed"
                    accent: Theme.goldBright
                }
                QuickChamberCard {
                    chamberId: "files"
                    glyph: "\uD83D\uDCC1"
                    title: "File Manager"
                    subtitle: "Two-way file transfer"
                    accent: Theme.ember
                }
                QuickChamberCard {
                    chamberId: "clipboard"
                    glyph: "\uD83D\uDCCB"
                    title: "Clipboard"
                    subtitle: "Sync text both ways"
                    accent: Theme.arcane
                }
            }

            Item { width: 1; height: 28 }

            // Sever the Link + Forget Device actions
            Row {
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: 12

                Rectangle {
                    id: severBtn
                    height: 44
                    width: severRow.implicitWidth + 44
                    radius: 22
                    color: severMouse.containsMouse
                           ? Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.28)
                           : Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.12)
                    border.width: 1.2
                    border.color: severMouse.containsMouse
                                  ? Theme.blood
                                  : Qt.rgba(Theme.blood.r, Theme.blood.g, Theme.blood.b, 0.55)

                    Behavior on color { ColorAnimation { duration: 140 } }

                    Row {
                        id: severRow
                        anchors.centerIn: parent
                        spacing: 8
                        Text {
                            text: "\u23FB"
                            color: severMouse.containsMouse ? "white" : Theme.blood
                            font.pixelSize: 13
                            anchors.verticalCenter: parent.verticalCenter
                        }
                        Text {
                            text: "Sever the Link"
                            color: severMouse.containsMouse ? "white" : Theme.textPrimary
                            font.family: Theme.bodyFont
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            anchors.verticalCenter: parent.verticalCenter
                        }
                    }

                    MouseArea {
                        id: severMouse
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onClicked: towerServer.sever()
                    }
                }

                Rectangle {
                    visible: towerServer.hasTrustedDevice
                    height: 44
                    width: forgetBoundText.implicitWidth + 32
                    radius: 22
                    color: forgetBoundMouse.containsMouse ? Theme.panelAlt : "transparent"
                    border.width: 1
                    border.color: forgetBoundMouse.containsMouse ? Theme.panelBorder : Qt.rgba(Theme.panelBorder.r, Theme.panelBorder.g, Theme.panelBorder.b, 0.6)

                    Behavior on color { ColorAnimation { duration: 140 } }

                    Text {
                        id: forgetBoundText
                        anchors.centerIn: parent
                        text: "Forget Device"
                        color: forgetBoundMouse.containsMouse ? Theme.blood : Theme.textMuted
                        font.family: Theme.bodyFont
                        font.pixelSize: 13
                        font.weight: Font.DemiBold
                    }

                    MouseArea {
                        id: forgetBoundMouse
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        onClicked: towerServer.forgetTrustedDevice()
                    }
                }
            }
        }
    }

    component QuickChamberCard: Rectangle {
        id: card
        property string chamberId: ""
        property string glyph: ""
        property string title: ""
        property string subtitle: ""
        property color accent: Theme.goldBright

        width: 164
        height: 118
        radius: 16
        color: cardMouse.containsMouse ? Theme.panelAlt : Theme.panel
        border.width: cardMouse.containsMouse ? 1.5 : 1
        border.color: cardMouse.containsMouse
                      ? Theme.arcaneBright
                      : Theme.panelBorder

        Behavior on color { ColorAnimation { duration: 150 } }
        Behavior on border.color { ColorAnimation { duration: 150 } }

        Column {
            anchors.centerIn: parent
            spacing: 7
            width: parent.width - 20

            Rectangle {
                anchors.horizontalCenter: parent.horizontalCenter
                width: 40
                height: 40
                radius: 12
                color: Qt.rgba(card.accent.r, card.accent.g, card.accent.b, 0.16)
                border.width: 1
                border.color: Qt.rgba(card.accent.r, card.accent.g, card.accent.b, 0.35)

                Text {
                    anchors.centerIn: parent
                    text: card.glyph
                    font.pixelSize: 18
                }
            }

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: card.title
                color: cardMouse.containsMouse ? Theme.goldBright : Theme.textPrimary
                font.family: Theme.bodyFont
                font.pixelSize: 14
                font.weight: Font.DemiBold
            }

            Text {
                anchors.horizontalCenter: parent.horizontalCenter
                text: card.subtitle
                color: Theme.textMuted
                font.family: Theme.bodyFont
                font.pixelSize: 11
                horizontalAlignment: Text.AlignHCenter
                elide: Text.ElideRight
                width: parent.width
            }
        }

        MouseArea {
            id: cardMouse
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            onClicked: root.chamberRequested(card.chamberId)
        }
    }
}
